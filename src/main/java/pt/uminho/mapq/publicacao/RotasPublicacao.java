package pt.uminho.mapq.publicacao;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.camel.Exchange;
import org.apache.camel.LoggingLevel;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.http.base.HttpOperationFailedException;
import org.apache.camel.model.dataformat.JsonLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;

import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.ClienteEstadoEnvio.TransicaoInvalida;
import pt.uminho.mapq.comum.Config;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
import pt.uminho.mapq.comum.Mensagens.ResolucaoDeAlertas;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de publicação ({P3}). Filter F5 Publicar: {UC2.6.2.c} Gestor de publicação e {UC1.2.i.2} Ligação ao
 * Portal MAP (CKAN), o único ponto que fala com o portal (RS01, DC7).
 *
 * UC2.6.2 em dois passos, as duas operações que o MAP-Q usa no CKAN (M1, secção 9.2):
 * <ol>
 *   <li>publicar a nova versão do dataset (resource_create, com a ligação para o ficheiro original);</li>
 *   <li>atualizar os metadados do dataset com o selo, a pontuação e a indicação NAP (package_patch).</li>
 * </ol>
 * Cenário de falha S3: se o portal não responder no passo 1, o envio passa a "a aguardar publicação"; se falhar
 * só no passo 2, passa a "a aguardar metadados" (UC2.6.2, fluxo 3a), para ficar registado que o portal ainda
 * mostra o selo antigo. Em ambos os casos só o passo que falhou é repetido, com espera crescente.
 * <p>
 * As novas tentativas têm um prazo (PUBLICACAO_PRAZO_MS, por omissão 1 hora), contado desde a classificação do envio.
 * Se o portal não voltar a tempo, a F5 cancela a publicação: o envio passa a "publicação cancelada", a mensagem fica
 * no tópico rejeitados com o motivo (para se poder publicar mais tarde sem nova validação) e a F5 escreve no tópico
 * falhas, para a F6 abrir um alerta e a F7 avisar o publicador de que tem de voltar a enviar. Assim um portal em baixo
 * durante muito tempo não prende a fila para sempre sem ninguém saber, e nada se perde (RNF05): a validação e o selo
 * ficam registados. Enquanto isso, a validação dos envios seguintes continua (RNF19). Quando um envio do dataset é
 * publicado, a F5 pede à F6 que resolva o alerta da publicação cancelada.
 */
public class RotasPublicacao extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasPublicacao.class);

    private static final String PASSO = "passo";
    private static final String PASSO_VERSAO = "publicar a versão";
    private static final String PASSO_METADADOS = "atualizar os metadados";
    private static final String PASSO_ESTADO = "marcar como publicado";

    /** DC7: espera inicial e máxima entre novas tentativas (PUBLICACAO_ESPERA_INICIAL_MS e _MAXIMA_MS). */
    private static final long ESPERA_INICIAL_MS = Long.parseLong(Config.env("PUBLICACAO_ESPERA_INICIAL_MS", "2000"));
    private static final long ESPERA_MAXIMA_MS = Long.parseLong(Config.env("PUBLICACAO_ESPERA_MAXIMA_MS", "30000"));
    /** Prazo para publicar, contado desde a classificação do envio (PUBLICACAO_PRAZO_MS; por omissão, 1 hora). */
    private static final long PRAZO_MS = Long.parseLong(Config.env("PUBLICACAO_PRAZO_MS", "3600000"));

    /** De onde a F5 lê (TOPICO_F5_ENTRADA; por omissão, prontos-a-publicar). */
    private static final String ENTRADA = Topicos.topico("F5_ENTRADA", Topicos.PRONTOS_A_PUBLICAR);
    /** Para onde a F5 escreve a publicação cancelada e a sua resolução (TOPICO_F5_FALHAS; por omissão, falhas). */
    private static final String FALHAS = Topicos.topico("F5_FALHAS", Topicos.FALHAS);

    private final ClienteEstadoEnvio estado;

    public RotasPublicacao(ClienteEstadoEnvio estado) {
        this.estado = estado;
    }

    @Override
    public void configure() {
        // DC7: o portal ou o Gestor do estado não respondem: repete o passo que falhou, com espera crescente
        // (2 s, 4 s, 8 s... até 30 s), enquanto estiver dentro do prazo; depois do prazo, cancela a publicação
        onException(HttpOperationFailedException.class, IOException.class)
                .retryWhile(this::dentroDoPrazo)
                .redeliveryDelay(ESPERA_INICIAL_MS)
                .useExponentialBackOff()
                .backOffMultiplier(2.0)
                .maximumRedeliveryDelay(ESPERA_MAXIMA_MS)
                .retryAttemptedLogLevel(LoggingLevel.WARN)
                .onRedelivery(this::marcarAguardar)
                .handled(true)
                .process(this::cancelar)
                .setBody(exchangeProperty("rejeitada"))
                .setProperty("topicoDestino", constant(Topicos.rejeitados()))
                .process(Topicos::prepararEnvio)
                .marshal().json()
                .to(Topicos.produzir(Topicos.rejeitados()))
                .setBody(exchangeProperty("falha"))
                .setProperty("topicoDestino", constant(FALHAS))
                .process(Topicos::prepararEnvio)
                .marshal().json()
                .to(Topicos.produzir(FALHAS));

        // o envio já não está num estado publicável (ex.: mensagem repetida de um envio já publicado)
        onException(TransicaoInvalida.class)
                .handled(true)
                .log(LoggingLevel.WARN, "Publicação ignorada: ${exception.message}");

        // mensagem que não se consegue ler, ou outro erro permanente: vai para os rejeitados, com o motivo (DC6),
        // em vez de parar as publicações seguintes
        onException(JsonProcessingException.class, Exception.class)
                .handled(true)
                .process(e -> paraRejeitados(e))
                .marshal().json()
                .to(Topicos.produzir(Topicos.rejeitados()));

        // as novas tentativas seguram a leitura do tópico: dá-se ao consumidor o prazo e mais 5 min antes de o Kafka
        // o considerar parado (com o portal em baixo, os envios seguintes ficam na fila, sem se perderem)
        from(Topicos.consumir(ENTRADA, "mapq-publicacao",
                "maxPollRecords=1&maxPollIntervalMs=" + Math.min(Integer.MAX_VALUE, PRAZO_MS + 300_000)))
                .routeId("F5-publicar")
                .setProperty("original", body())
                .unmarshal().json(JsonLibrary.Jackson, ProntoAPublicar.class)
                .process(this::prepararVersao)
                .log("A publicar o envio ${exchangeProperty.idEnvio} no Portal MAP: nova versão")
                .to("{{ckan.url}}/api/3/action/resource_create")
                .process(this::prepararMetadados)
                .log("A publicar o envio ${exchangeProperty.idEnvio} no Portal MAP: selo, pontuação e indicação NAP")
                .to("{{ckan.url}}/api/3/action/package_patch")
                .process(this::marcarPublicado)
                .log("Envio ${exchangeProperty.idEnvio} publicado no Portal MAP")
                // resolve o alerta de uma publicação cancelada antes, do mesmo dataset, se houver (UC7.3)
                .setBody(e -> ResolucaoDeAlertas.publicado(e.getProperty("pronto", ProntoAPublicar.class)))
                .setProperty("topicoDestino", constant(FALHAS))
                .process(Topicos::prepararEnvio)
                .marshal().json()
                .to(Topicos.produzir(FALHAS));
    }

    /** Passo 1 (UC2.6.2, passos 1 e 2): a nova versão, com a ligação para o ficheiro original no MAP-Q. */
    private void prepararVersao(Exchange e) {
        ProntoAPublicar p = e.getIn().getBody(ProntoAPublicar.class);
        e.setProperty("pronto", p);
        e.setProperty("idEnvio", p.id());
        e.setProperty(PASSO, PASSO_VERSAO);
        Map<String, Object> pedido = new LinkedHashMap<>();
        pedido.put("package_id", p.dataset());
        pedido.put("name", "Envio " + p.id());
        pedido.put("description", p.formato() + " recebido pelo MAP-Q e validado em " + p.classificadoEm());
        pedido.put("format", p.formato());
        pedido.put("url", Config.urlPublico() + "/api/envios/" + p.id() + "/ficheiro");
        pedidoCkan(e, pedido);
    }

    /** Passo 2 (UC2.6.2, passos 3 e 4): selo, pontuação e indicação NAP nos metadados do dataset (RF04, RN06). */
    private void prepararMetadados(Exchange e) {
        ProntoAPublicar p = e.getProperty("pronto", ProntoAPublicar.class);
        e.setProperty(PASSO, PASSO_METADADOS);
        Map<String, Object> pedido = Map.of(
                "id", p.dataset(),
                "extras", List.of(
                        Map.of("key", "mapq_selo", "value", p.selo()),
                        Map.of("key", "mapq_pontuacao", "value", String.valueOf(p.pontuacao())),
                        Map.of("key", "mapq_indicacao_nap", "value", String.valueOf(p.indicacaoNap())),
                        Map.of("key", "mapq_relatorio", "value", Config.urlPublico() + "/api/envios/" + p.id())));
        pedidoCkan(e, pedido);
    }

    private static void pedidoCkan(Exchange e, Map<String, Object> pedido) {
        e.getIn().removeHeaders("*");
        e.getIn().setHeader(Exchange.HTTP_METHOD, "POST");
        e.getIn().setHeader(Exchange.CONTENT_TYPE, "application/json");
        e.getIn().setHeader("Authorization", Config.env("CKAN_API_KEY", "chave-de-demonstracao"));
        e.getIn().setBody(Json.texto(pedido));
    }

    /**
     * Antes de cada nova tentativa (S3): o envio passa a "a aguardar publicação" se o portal falhou a publicar a
     * versão, ou a "a aguardar metadados" se a versão já está publicada e só faltam os metadados. Cada estado é
     * pedido uma só vez ao Gestor do estado do envio.
     */
    private void marcarAguardar(Exchange e) {
        String passo = e.getProperty(PASSO, String.class);
        EstadoEnvio novo = PASSO_VERSAO.equals(passo) ? EstadoEnvio.A_AGUARDAR_PUBLICACAO
                : PASSO_METADADOS.equals(passo) ? EstadoEnvio.A_AGUARDAR_METADADOS : null;
        if (novo == null || novo.name().equals(e.getProperty("estadoMarcado", String.class))) {
            return;
        }
        String id = e.getProperty("idEnvio", String.class);
        try {
            estado.mudar(id, novo, "Portal MAP não respondeu ao " + passo);
            e.setProperty("estadoMarcado", novo.name());
            LOG.warn("Portal MAP indisponível ao {}: envio {} fica \"{}\"", passo, id, novo.descricao());
        } catch (Exception ex) {
            LOG.warn("Não foi possível marcar o envio {} como \"{}\": {}", id, novo.descricao(), ex.getMessage());
        }
    }

    /**
     * Continua a tentar enquanto não passar o prazo desde a classificação. Uma falha ao marcar o envio como publicado
     * (o Gestor do estado, dentro do MAP-Q) repete-se sempre: o envio já está no portal e não deve ser cancelado.
     */
    boolean dentroDoPrazo(Exchange e) {
        if (PASSO_ESTADO.equals(e.getProperty(PASSO, String.class))) {
            return true;
        }
        ProntoAPublicar p = e.getProperty("pronto", ProntoAPublicar.class);
        return p == null || p.classificadoEm() == null
                || Instant.now().isBefore(Instant.parse(p.classificadoEm()).plusMillis(PRAZO_MS));
    }

    /**
     * Fim do prazo: o envio passa a "publicação cancelada" e prepara as duas mensagens a escrever, a original para o
     * tópico rejeitados (com o motivo) e a falha para o tópico falhas (alerta e aviso ao publicador).
     */
    private void cancelar(Exchange e) {
        ProntoAPublicar p = e.getProperty("pronto", ProntoAPublicar.class);
        String passo = e.getProperty(PASSO, String.class);
        String prazo = humano(Duration.ofMillis(PRAZO_MS));
        String motivo = PASSO_METADADOS.equals(passo)
                ? "O Portal MAP não respondeu durante " + prazo + ": a nova versão ficou publicada, mas o selo, a pontuação"
                        + " e a indicação NAP não foram escritos nos metadados. Volte a enviar o ficheiro."
                : "O Portal MAP não respondeu durante " + prazo + ": a publicação foi cancelada e a versão anterior"
                        + " continua no portal. A validação ficou registada (selo " + p.selo() + ", " + p.pontuacao()
                        + " pontos). Volte a enviar o ficheiro.";
        try {
            estado.mudar(p.id(), EstadoEnvio.PUBLICACAO_CANCELADA, motivo);
        } catch (Exception ex) {
            LOG.warn("Não foi possível marcar o envio {} como \"{}\": {}", p.id(),
                    EstadoEnvio.PUBLICACAO_CANCELADA.descricao(), ex.getMessage());
        }
        LOG.warn("F5 Publicar - Envio {}: o Portal MAP não respondeu durante {} ao {}; publicação cancelada", p.id(),
                prazo, passo);
        e.setProperty("rejeitada", MensagemRejeitada.de(ENTRADA, "F5 Publicar", "publicação cancelada: " + motivo,
                e.getProperty("original", String.class)));
        e.setProperty("falha", FalhaDeQualidade.publicacaoCancelada(p, motivo));
    }

    /** O prazo em palavras ("1 hora", "2 minutos", "30 segundos"). */
    static String humano(Duration d) {
        long s = d.toSeconds();
        if (s % 3600 == 0) {
            return s / 3600 + (s == 3600 ? " hora" : " horas");
        }
        if (s % 60 == 0) {
            return s / 60 + (s == 60 ? " minuto" : " minutos");
        }
        return s + " segundos";
    }

    private void marcarPublicado(Exchange e) throws Exception {
        e.setProperty(PASSO, PASSO_ESTADO);
        estado.mudar(e.getProperty("idEnvio", String.class), EstadoEnvio.PUBLICADO,
                "publicado no Portal MAP, com o selo e a pontuação nos metadados");
    }

    private static void paraRejeitados(Exchange e) {
        Throwable causa = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
        String motivo = causa == null ? "erro desconhecido"
                : causa.getClass().getSimpleName() + (causa.getMessage() == null ? "" : ": " + causa.getMessage());
        LOG.warn("Mensagem do tópico {} posta nos rejeitados: {}", ENTRADA, motivo);
        MensagemRejeitada m = MensagemRejeitada.de(ENTRADA, "F5 Publicar", motivo,
                e.getProperty("original", String.class));
        e.getIn().setBody(m);
        Topicos.prepararEnvio(e);
    }
}
