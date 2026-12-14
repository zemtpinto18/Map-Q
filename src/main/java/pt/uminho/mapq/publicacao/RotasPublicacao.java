package pt.uminho.mapq.publicacao;

import java.io.IOException;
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
import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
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
 * mostra o selo antigo. Em ambos os casos só o passo que falhou é repetido, com espera crescente, até o portal
 * voltar. Nada se perde (RNF05) e a validação dos envios seguintes continua (RNF19).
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

    /** De onde a F5 lê (TOPICO_F5_ENTRADA; por omissão, prontos-a-publicar). */
    private static final String ENTRADA = Topicos.topico("F5_ENTRADA", Topicos.PRONTOS_A_PUBLICAR);

    private final ClienteEstadoEnvio estado;

    public RotasPublicacao(ClienteEstadoEnvio estado) {
        this.estado = estado;
    }

    @Override
    public void configure() {
        // DC7: o portal ou o Gestor do estado não respondem: repete o passo que falhou, com espera crescente
        // (2 s, 4 s, 8 s... até 30 s), sem limite
        onException(HttpOperationFailedException.class, IOException.class)
                .maximumRedeliveries(-1)
                .redeliveryDelay(ESPERA_INICIAL_MS)
                .useExponentialBackOff()
                .backOffMultiplier(2.0)
                .maximumRedeliveryDelay(ESPERA_MAXIMA_MS)
                .retryAttemptedLogLevel(LoggingLevel.WARN)
                .onRedelivery(this::marcarAguardar);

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

        // as novas tentativas seguram a leitura do tópico: dá-se ao consumidor até 15 min antes de o Kafka
        // o considerar parado (com o portal em baixo, os envios seguintes ficam na fila, sem se perderem)
        from(Topicos.consumir(ENTRADA, "mapq-publicacao", "maxPollRecords=1&maxPollIntervalMs=900000"))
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
                .log("Envio ${exchangeProperty.idEnvio} publicado no Portal MAP");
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
