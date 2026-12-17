package pt.uminho.mapq.rececao;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pt.uminho.mapq.comum.ArmazenamentoObjetos;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.BaseDados.Fonte;
import pt.uminho.mapq.comum.Config;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Formato;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.EnvioRegistado;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de receção ({P1}). Filter F1 Receber ficheiro: {UC1.2.i.1} API de envio de ficheiros,
 * {UC1.1.c} Receção de ficheiros, {UC1.3.c} Identificador de formato e tipo e {UC1.4.c} Gestor do estado do envio.
 *
 * Corre atrás do balanceador de carga, com várias réplicas (vista física do M2). A interface web está noutro
 * nó, o servidor web ({@link pt.uminho.mapq.web.RotasWeb}).
 *
 * Diagrama S1 do M2: tudo o que a resposta precisa é feito de forma síncrona e rápida; a validação segue por
 * mensagem no tópico envios, e o operador recebe "202 Aceite" sem esperar por ela (DC2, RNF17).
 */
public class RotasRececao extends RouteBuilder {

    /** Máximo de intervalos de regularidade que as regras de qualidade aceitam (RegrasQualidade, 1 a 24). */
    static final int MAX_INTERVALOS = 24;

    /** Para onde a F1 escreve (TOPICO_F1_SAIDA; por omissão, envios). */
    private final String saida = Topicos.topico("F1_SAIDA", Topicos.ENVIOS);

    private static final Logger LOG = LoggerFactory.getLogger(RotasRececao.class);

    private final BaseDados bd;
    private final ArmazenamentoObjetos arquivo;
    private final GestorEstadoEnvio gestor;

    public RotasRececao(BaseDados bd, ArmazenamentoObjetos arquivo) {
        this.bd = bd;
        this.arquivo = arquivo;
        this.gestor = new GestorEstadoEnvio(bd);
    }

    @Override
    public void configure() {
        // RNF17: se a base de dados ou o Kafka não responderem, recusa logo, em vez de deixar o pedido pendurado
        onException(Exception.class)
                .handled(true)
                .log("Pedido recusado: ${exception.message}")
                .process(e -> Json.responder(e, 503, Json.erro("Serviço temporariamente indisponível. Tente mais tarde.")));

        // F1 Receber ficheiro (S1, mensagens 1 a 9)
        from("platform-http:/api/envios?httpMethodRestrict=POST").routeId("F1-receber-ficheiro")
                .process(this::receber)
                .choice()
                    .when(exchangeProperty("evento").isNotNull())
                        .to("direct:entregar-envio")
                .end();

        // Mensagem 8 do S1: envioRegistado(id, referência) no tópico envios. O "202 Aceite" só é dado depois de o
        // Kafka confirmar que guardou a mensagem nas suas réplicas (acks=all): um envio aceite nunca se perde
        // (RNF05). Se o Kafka não a aceitar, o envio não é aceite e o operador é avisado para repetir (UC1.4, 1a).
        from("direct:entregar-envio").routeId("F1-entregar-no-topico-envios")
                .doTry()
                    .setProperty("resposta", body())
                    .setBody(exchangeProperty("evento"))
                    .process(Topicos::prepararEnvio)
                    .marshal().json()
                    .to(Topicos.produzir(saida))
                    .log("Envio ${exchangeProperty.idEnvio} registado e entregue no tópico " + saida)
                    .process(e -> {
                        e.getMessage().removeHeaders("*");
                        e.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, 202);
                        e.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/json; charset=utf-8");
                        e.getMessage().setBody(e.getProperty("resposta"));
                    })
                .doCatch(Exception.class)
                    .process(this::envioNaoEncaminhado)
                .end();

        // O ficheiro original de um envio aprovado, para o Portal MAP o ir buscar quando publica a versão (UC2.6.2)
        from("platform-http:/api/envios/{id}/ficheiro?httpMethodRestrict=GET").routeId("ficheiro-do-envio")
                .process(this::devolverFicheiro);

        // Consulta do estado e do relatório de um envio (UC6.1, UC6.2)
        from("platform-http:/api/envios/{id}?httpMethodRestrict=GET").routeId("consultar-envio")
                .process(e -> {
                    Optional<Map<String, Object>> r = bd.consultarEnvio(e.getIn().getHeader("id", String.class));
                    if (r.isPresent()) {
                        Json.responder(e, 200, r.get());
                    } else {
                        Json.responder(e, 404, Json.erro("Envio não encontrado"));
                    }
                });

        // {UC1.4.c} Gestor do estado do envio: pedidos síncronos dos nós de validação e de publicação
        from("platform-http:/interno/envios/{id}/estado?httpMethodRestrict=POST").routeId("gestor-estado-envio")
                .process(e -> {
                    String id = e.getIn().getHeader("id", String.class);
                    String para = e.getIn().getHeader("para", String.class);
                    String motivo = e.getIn().getHeader("motivo", String.class);
                    EstadoEnvio novo;
                    try {
                        novo = EstadoEnvio.valueOf(para);
                    } catch (IllegalArgumentException | NullPointerException ex) {
                        Json.responder(e, 400, Json.erro("Estado desconhecido: " + para));
                        return;
                    }
                    switch (gestor.mudar(id, novo, motivo)) {
                        case MUDADO, JA_ESTAVA -> Json.responder(e, 200, Map.of("id", id, "estado", novo.descricao()));
                        case NAO_EXISTE -> Json.responder(e, 404, Json.erro("Envio não encontrado"));
                        case INVALIDO -> Json.responder(e, 409, Json.erro("Transição inválida para " + novo.descricao()));
                    }
                });
    }

    private void receber(Exchange e) throws Exception {
        String idFonte = e.getIn().getHeader("X-Fonte", String.class);
        String chave = e.getIn().getHeader("X-Chave", String.class);
        String nome = e.getIn().getHeader("X-Nome-Ficheiro", "dados", String.class);
        long tamanhoDeclarado = e.getIn().getHeader(Exchange.CONTENT_LENGTH, -1L, Long.class);

        // {UC12.3.d} Registo de fontes: só fontes registadas e ativas podem enviar (UC1.2, passo 2 e fluxo 2a)
        Optional<Fonte> fonte = bd.autenticarFonte(idFonte, chave);
        if (fonte.isEmpty()) {
            recusar(e, 401, idFonte, nome, tamanhoDeclarado, "Fonte não registada ou credenciais inválidas");
            return;
        }
        // UC1.1, fluxo 4b: ficheiro acima do tamanho máximo
        if (tamanhoDeclarado > Config.maxTamanhoBytes()) {
            recusar(e, 413, idFonte, nome, tamanhoDeclarado, "O ficheiro passa do tamanho máximo de "
                    + Config.maxTamanhoBytes() / (1024 * 1024) + " MB");
            return;
        }
        byte[] dados = e.getIn().getBody(byte[].class);
        if (dados == null || dados.length == 0) {
            recusar(e, 400, idFonte, nome, 0, "O pedido não tem ficheiro"); // UC1.1, fluxo 4b: ficheiro vazio
            return;
        }
        if (dados.length > Config.maxTamanhoBytes()) {
            recusar(e, 413, idFonte, nome, dados.length, "O ficheiro passa do tamanho máximo de "
                    + Config.maxTamanhoBytes() / (1024 * 1024) + " MB");
            return;
        }
        // {UC1.3.c} Identificador de formato e tipo (UC1.3, fluxo 2a: formato não suportado)
        Optional<Formato> formato = IdentificadorFormato.identificar(dados, nome);
        if (formato.isEmpty()) {
            recusar(e, 415, idFonte, nome, dados.length,
                    "Formato não suportado. Aceites: GTFS (zip), GeoJSON, CSV e KML (RNF12)");
            return;
        }
        // o dataset: o que o publicador escolheu (X-Dataset), que tem de ser desta fonte e deste formato; sem escolha,
        // o único dataset da fonte com este formato (UC1.3, fluxo 3a: o formato não corresponde ao dataset)
        String escolhido = e.getIn().getHeader("X-Dataset", String.class);
        Optional<String> dataset;
        if (escolhido != null && !escolhido.isBlank()) {
            Optional<String[]> ff = bd.fonteEFormatoDoDataset(escolhido.trim());
            if (ff.isEmpty() || !ff.get()[0].equals(fonte.get().id())) {
                recusar(e, 422, idFonte, nome, dados.length, "O dataset " + escolhido.trim() + " não é da fonte "
                        + fonte.get().id() + ". Datasets desta fonte: " + String.join(", ", bd.formatosDaFonte(fonte.get().id())));
                return;
            }
            if (!ff.get()[1].equals(formato.get().name())) {
                recusar(e, 422, idFonte, nome, dados.length, "O dataset " + escolhido.trim() + " recebe ficheiros "
                        + ff.get()[1] + " e o ficheiro enviado é " + formato.get().name()
                        + ". Escolha o dataset certo ou envie um ficheiro " + ff.get()[1] + ".");
                return;
            }
            dataset = Optional.of(escolhido.trim());
        } else {
            List<String> candidatos = bd.datasetsDaFonte(fonte.get().id(), formato.get());
            if (candidatos.isEmpty()) {
                List<String> aceites = bd.formatosDaFonte(fonte.get().id());
                recusar(e, 422, idFonte, nome, dados.length, "A fonte " + fonte.get().id() + " não tem nenhum dataset "
                        + "registado para o formato " + formato.get().name() + ". Datasets desta fonte: "
                        + (aceites.isEmpty() ? "nenhum" : String.join(", ", aceites)));
                return;
            }
            if (candidatos.size() > 1) {
                recusar(e, 422, idFonte, nome, dados.length, "A fonte " + fonte.get().id() + " tem vários datasets "
                        + formato.get().name() + " (" + String.join(", ", candidatos) + "): indique o dataset no cabeçalho X-Dataset.");
                return;
            }
            dataset = Optional.of(candidatos.get(0));
        }
        String id = UUID.randomUUID().toString();
        // DC4: o ficheiro fica no armazenamento; a mensagem leva só a referência
        String referencia = arquivo.guardar(id, nome, dados);
        // {UC1.4.c}/{UC1.4.d}: regista o envio com o estado "em validação"
        bd.registarEnvio(id, fonte.get(), dataset.get(), formato.get(), referencia, nome, dados.length);

        e.setProperty("idEnvio", id);
        // RN08: intervalos entre os envios do dataset, lidos do Arquivo de envios (repositório da F1) e passados na
        // mensagem, para a F4 calcular a regularidade sem ler a base de dados (os filters só comunicam por tópicos)
        List<Integer> intervalos = bd.intervalosAteEnvio(id, MAX_INTERVALOS);
        e.setProperty("evento", EnvioRegistado.de(id, fonte.get().id(), dataset.get(), formato.get(), referencia, nome,
                intervalos));
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("id", id);
        resposta.put("estado", EstadoEnvio.EM_VALIDACAO.descricao());
        resposta.put("formato", formato.get().name());
        resposta.put("dataset", dataset.get());
        resposta.put("consultar", "/api/envios/" + id);
        e.getMessage().setBody(Json.texto(resposta));
    }

    /** Recusa o pedido e regista a tentativa (RFT03: todas as tentativas ficam registadas). */
    private void recusar(Exchange e, int codigo, String fonte, String nome, long tamanho, String motivo) {
        try {
            bd.registarTentativaRecusada(fonte, nome, Math.max(tamanho, 0), codigo, motivo);
        } catch (Exception ex) {
            LOG.warn("Não foi possível registar a tentativa recusada: {}", ex.getMessage());
        }
        Json.responder(e, codigo, Json.erro(motivo));
    }

    /**
     * O Kafka não aceitou a mensagem: o envio não segue para validação. Fica rejeitado, com o motivo, e o operador
     * recebe 503 para repetir. Assim nenhum envio fica parado em "em validação" sem ninguém o tratar.
     */
    private void envioNaoEncaminhado(Exchange e) {
        String id = e.getProperty("idEnvio", String.class);
        Throwable causa = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
        String motivo = "Não foi possível entregar o envio à validação (" + (causa == null ? "Kafka indisponível"
                : causa.getClass().getSimpleName()) + "). Repita o envio.";
        LOG.warn("Envio {} não encaminhado: {}", id, causa == null ? "" : causa.getMessage());
        try {
            gestor.mudar(id, EstadoEnvio.REJEITADO, motivo);
        } catch (Exception ex) {
            LOG.warn("Não foi possível marcar o envio {} como rejeitado: {}", id, ex.getMessage());
        }
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("erro", motivo);
        corpo.put("id", id);
        Json.responder(e, 503, corpo);
    }

    /** Só os envios aprovados (a publicar ou publicados) estão disponíveis; os outros respondem 404. */
    private void devolverFicheiro(Exchange e) throws Exception {
        String id = e.getIn().getHeader("id", String.class);
        Optional<BaseDados.FicheiroDoEnvio> f = bd.ficheiroDoEnvio(id);
        if (f.isEmpty() || f.get().estado() == EstadoEnvio.EM_VALIDACAO || f.get().estado() == EstadoEnvio.REJEITADO) {
            Json.responder(e, 404, Json.erro("Ficheiro não disponível"));
            return;
        }
        byte[] dados = arquivo.ler(f.get().referencia());
        String nome = f.get().nome() == null ? "ficheiro" : f.get().nome().replaceAll("[^A-Za-z0-9._-]", "_");
        e.getMessage().removeHeaders("*");
        e.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, 200);
        e.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/octet-stream");
        e.getMessage().setHeader("Content-Disposition", "attachment; filename=\"" + nome + "\"");
        e.getMessage().setBody(dados);
    }
}
