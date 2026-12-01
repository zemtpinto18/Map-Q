package pt.uminho.mapq.rececao;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;

import pt.uminho.mapq.comum.ArmazenamentoObjetos;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.BaseDados.Fonte;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Formato;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.EnvioRegistado;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de receção ({P1}). Filter F1 Receber ficheiro: {UC1.2.i.1} API de envio de ficheiros,
 * {UC1.1.c} Receção de ficheiros, {UC1.3.c} Identificador de formato e tipo e {UC1.4.c} Gestor do estado do envio.
 *
 * Diagrama S1 do M2: tudo o que a resposta precisa é feito de forma síncrona e rápida; a validação segue por
 * mensagem no tópico envios, e o operador recebe "202 Aceite" sem esperar por ela (DC2, RNF17).
 */
public class RotasRececao extends RouteBuilder {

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
                        .setProperty("resposta", body())
                        .setBody(exchangeProperty("evento"))
                        .process(Topicos::prepararEnvio)
                        .marshal().json()
                        .to(Topicos.produzir(Topicos.ENVIOS))
                        .log("Envio ${exchangeProperty.idEnvio} registado e entregue no tópico envios")
                        .process(e -> {
                            e.getMessage().removeHeaders("*");
                            e.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, 202);
                            e.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/json; charset=utf-8");
                            e.getMessage().setBody(e.getProperty("resposta"));
                        })
                .end();

        // Consulta do estado e do relatório de um envio (UC6.1, UC6.2), para a demonstração
        from("platform-http:/api/envios/{id}?httpMethodRestrict=GET").routeId("consultar-envio")
                .process(e -> {
                    Optional<Map<String, Object>> r = bd.consultarEnvio(e.getIn().getHeader("id", String.class));
                    if (r.isPresent()) {
                        Json.responder(e, 200, r.get());
                    } else {
                        Json.responder(e, 404, Json.erro("Envio não encontrado"));
                    }
                });

        // ------------------------------------------------------------ interface web (UC1.1, UC6.1, UC6.2)
        String pagina = recurso("/web/index.html");
        from("platform-http:/?httpMethodRestrict=GET").routeId("interface-web")
                .process(e -> {
                    e.getMessage().removeHeaders("*");
                    e.getMessage().setHeader(Exchange.CONTENT_TYPE, "text/html; charset=utf-8");
                    e.getMessage().setBody(pagina);
                });
        from("platform-http:/api/lista-envios?httpMethodRestrict=GET").routeId("listar-envios")
                .process(e -> Json.responder(e, 200, bd.listarEnvios(40)));
        from("platform-http:/api/catalogo?httpMethodRestrict=GET").routeId("listar-catalogo")
                .process(e -> Json.responder(e, 200, bd.listarCatalogo()));
        from("platform-http:/api/fontes?httpMethodRestrict=GET").routeId("listar-fontes")
                .process(e -> Json.responder(e, 200, bd.listarFontes()));
        from("platform-http:/api/avisos?httpMethodRestrict=GET").routeId("listar-avisos")
                .process(e -> Json.responder(e, 200, bd.listarAvisos(8)));
        // ficheiros de exemplo, para a demonstração com um clique
        from("platform-http:/exemplos/{nome}?httpMethodRestrict=GET").routeId("ficheiros-exemplo")
                .process(e -> {
                    String nome = e.getIn().getHeader("nome", String.class);
                    byte[] dados = nome != null && nome.matches("[a-z0-9-]+\\.(zip|geojson|csv)")
                            ? recursoBytes("/exemplos/" + nome) : null;
                    if (dados == null) {
                        Json.responder(e, 404, Json.erro("Exemplo não encontrado"));
                        return;
                    }
                    e.getMessage().removeHeaders("*");
                    e.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/octet-stream");
                    e.getMessage().setBody(dados);
                });
        // estado do Portal MAP simulado, pedido pelo servidor (a página não fala diretamente com o simulador)
        from("platform-http:/api/demo/portal?httpMethodRestrict=GET").routeId("demo-portal")
                .process(e -> Json.responder(e, 200, Json.MAPPER.readValue(
                        pedirAoSimulador("GET", "/simulador/publicados"), Map.class)));
        from("platform-http:/api/demo/portal/disponivel?httpMethodRestrict=POST").routeId("demo-portal-disponivel")
                .process(e -> {
                    String valor = String.valueOf(Boolean.parseBoolean(e.getIn().getHeader("valor", "true", String.class)));
                    Json.responder(e, 200, Json.MAPPER.readValue(
                            pedirAoSimulador("POST", "/simulador/disponivel?valor=" + valor), Map.class));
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

    private static String recurso(String caminho) {
        byte[] b = recursoBytes(caminho);
        return b == null ? "<h1>Interface não encontrada</h1>" : new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] recursoBytes(String caminho) {
        try (java.io.InputStream in = RotasRececao.class.getResourceAsStream(caminho)) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    private static final java.net.http.HttpClient HTTP = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(3)).build();

    private static String pedirAoSimulador(String metodo, String caminho) throws Exception {
        java.net.http.HttpRequest.Builder req = java.net.http.HttpRequest
                .newBuilder(java.net.URI.create(pt.uminho.mapq.comum.Config.ckanUrl() + caminho))
                .timeout(java.time.Duration.ofSeconds(5));
        req = "POST".equals(metodo) ? req.POST(java.net.http.HttpRequest.BodyPublishers.noBody()) : req.GET();
        return HTTP.send(req.build(), java.net.http.HttpResponse.BodyHandlers.ofString()).body();
    }

    private void receber(Exchange e) throws Exception {
        String idFonte = e.getIn().getHeader("X-Fonte", String.class);
        String chave = e.getIn().getHeader("X-Chave", String.class);
        String nome = e.getIn().getHeader("X-Nome-Ficheiro", "dados", String.class);

        // {UC12.3.d} Registo de fontes: só fontes registadas e ativas podem enviar (RFT03)
        Optional<Fonte> fonte = bd.autenticarFonte(idFonte, chave);
        if (fonte.isEmpty()) {
            Json.responder(e, 401, Json.erro("Fonte não registada ou credenciais inválidas"));
            return;
        }
        byte[] dados = e.getIn().getBody(byte[].class);
        if (dados == null || dados.length == 0) {
            Json.responder(e, 400, Json.erro("O pedido não tem ficheiro"));
            return;
        }
        // {UC1.3.c} Identificador de formato e tipo
        Optional<Formato> formato = IdentificadorFormato.identificar(dados, nome);
        if (formato.isEmpty()) {
            Json.responder(e, 415, Json.erro("Formato não suportado. Aceites: GTFS (zip), GeoJSON, CSV e KML (RNF12)"));
            return;
        }
        String id = UUID.randomUUID().toString();
        // DC4: o ficheiro fica no armazenamento; a mensagem leva só a referência
        String referencia = arquivo.guardar(id, nome, dados);
        // {UC1.4.c}/{UC1.4.d}: regista o envio com o estado "em validação"
        bd.registarEnvio(id, fonte.get(), formato.get(), referencia, nome, dados.length);

        e.setProperty("idEnvio", id);
        e.setProperty("evento", EnvioRegistado.de(id, fonte.get().id(), fonte.get().dataset(), formato.get(), referencia, nome));
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("id", id);
        resposta.put("estado", EstadoEnvio.EM_VALIDACAO.descricao());
        resposta.put("formato", formato.get().name());
        resposta.put("dataset", fonte.get().dataset());
        resposta.put("consultar", "/api/envios/" + id);
        e.getMessage().setBody(Json.texto(resposta));
    }
}
