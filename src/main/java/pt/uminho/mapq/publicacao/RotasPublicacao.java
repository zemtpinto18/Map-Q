package pt.uminho.mapq.publicacao;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.apache.camel.Exchange;
import org.apache.camel.LoggingLevel;
import org.apache.camel.builder.RouteBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.apache.camel.http.base.HttpOperationFailedException;
import org.apache.camel.model.dataformat.JsonLibrary;

import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.ClienteEstadoEnvio.TransicaoInvalida;
import pt.uminho.mapq.comum.Config;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de publicação ({P3}). Filter F5 Publicar: {UC2.6.2.c} Gestor de publicação e {UC1.2.i.2} Ligação ao
 * Portal MAP (CKAN), o único ponto que fala com o portal (RS01, DC7).
 *
 * Diagrama S3 do M2 (cenário de falha): se o portal não responder, o envio passa a "a aguardar publicação" e a
 * publicação é repetida com espera crescente até o portal voltar. Nada se perde (RNF05) e a validação dos
 * envios seguintes continua, porque já entregou o trabalho num tópico (RNF19).
 */
public class RotasPublicacao extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasPublicacao.class);

    private final ClienteEstadoEnvio estado;

    public RotasPublicacao(ClienteEstadoEnvio estado) {
        this.estado = estado;
    }

    @Override
    public void configure() {
        // DC7: novas tentativas com espera crescente (2 s, 4 s, 8 s... até 30 s), sem limite
        onException(HttpOperationFailedException.class, IOException.class)
                .maximumRedeliveries(-1)
                .redeliveryDelay(2000)
                .useExponentialBackOff()
                .backOffMultiplier(2.0)
                .maximumRedeliveryDelay(30000)
                .retryAttemptedLogLevel(LoggingLevel.WARN)
                .onRedelivery(this::marcarAguardar);

        // o envio já não está num estado publicável (ex.: mensagem repetida de um envio já publicado)
        onException(TransicaoInvalida.class)
                .handled(true)
                .log(LoggingLevel.WARN, "Publicação ignorada: ${exception.message}");

        // as novas tentativas seguram a leitura do tópico: dá-se ao consumidor até 15 min antes de o Kafka
        // o considerar parado (com o portal em baixo, os envios seguintes ficam na fila, sem se perderem)
        from(Topicos.consumir(Topicos.PRONTOS_A_PUBLICAR, "mapq-publicacao", "maxPollRecords=1&maxPollIntervalMs=900000"))
                .routeId("F5-publicar")
                .unmarshal().json(JsonLibrary.Jackson, ProntoAPublicar.class)
                .process(this::montarPedidoCkan)
                .log("A publicar o envio ${exchangeProperty.idEnvio} no Portal MAP")
                .to("{{ckan.url}}/api/3/action/package_patch")
                .process(this::marcarPublicado)
                .log("Envio ${exchangeProperty.idEnvio} publicado no Portal MAP");
    }

    /** {UC1.2.i.2} Ligação ao Portal MAP: pedido à API do CKAN com a versão, o selo, a pontuação e a indicação NAP. */
    private void montarPedidoCkan(Exchange e) {
        ProntoAPublicar p = e.getIn().getBody(ProntoAPublicar.class);
        e.setProperty("pronto", p);
        e.setProperty("idEnvio", p.id());
        Map<String, Object> pedido = Map.of(
                "id", p.dataset(),
                "extras", List.of(
                        Map.of("key", "mapq_selo", "value", p.selo()),
                        Map.of("key", "mapq_pontuacao", "value", String.valueOf(p.pontuacao())),
                        Map.of("key", "mapq_indicacao_nap", "value", String.valueOf(p.indicacaoNap())),
                        Map.of("key", "mapq_ultimo_envio", "value", p.id())),
                "resources", List.of(Map.of("name", p.formato() + " " + p.classificadoEm(), "url", p.referencia(),
                        "format", p.formato())));
        e.getIn().removeHeaders("*");
        e.getIn().setHeader(Exchange.HTTP_METHOD, "POST");
        e.getIn().setHeader(Exchange.CONTENT_TYPE, "application/json");
        e.getIn().setHeader("Authorization", Config.env("CKAN_API_KEY", "chave-de-demonstracao"));
        e.getIn().setBody(Json.texto(pedido));
    }

    /** Na primeira falha, o envio passa a "a aguardar publicação" (S3). */
    private void marcarAguardar(Exchange e) {
        Integer tentativa = e.getIn().getHeader(Exchange.REDELIVERY_COUNTER, Integer.class);
        if (tentativa != null && tentativa == 1) {
            String id = e.getProperty("idEnvio", String.class);
            try {
                estado.mudar(id, EstadoEnvio.A_AGUARDAR_PUBLICACAO, "Portal MAP não respondeu");
                LOG.warn("Portal MAP indisponível: envio {} fica a aguardar publicação", id);
            } catch (Exception ex) {
                LOG.warn("Não foi possível marcar o envio {} como a aguardar publicação: {}", id, ex.getMessage());
            }
        }
    }

    private void marcarPublicado(Exchange e) throws Exception {
        estado.mudar(e.getProperty("idEnvio", String.class), EstadoEnvio.PUBLICADO, "publicado no Portal MAP");
    }
}
