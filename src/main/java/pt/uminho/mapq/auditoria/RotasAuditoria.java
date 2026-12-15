package pt.uminho.mapq.auditoria;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.dataformat.JsonLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
import pt.uminho.mapq.comum.Topicos;

/**
 * Filter F8 Auditar publicação, usado no teste de recombinação do pipeline (guião do M3, secção 7): inserido entre a
 * F4 Classificar e a F5 Publicar sem alterar nenhum dos outros filters. Regista no log de auditoria cada decisão de
 * publicação (envio, dataset, selo, pontuação e indicação para o NAP) e passa a mensagem, sem a mudar, ao tópico
 * seguinte. Só existe quando o pipeline é recombinado com docker-compose.recombinar.yml.
 *
 * Como qualquer filter: lê de um tópico e escreve noutro, ambos da configuração (TOPICO_F8_ENTRADA e
 * TOPICO_F8_SAIDA), e uma mensagem que não consegue ler vai para o tópico rejeitados.
 */
public class RotasAuditoria extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasAuditoria.class);

    private final String entrada = Topicos.topico("F8_ENTRADA", "auditoria");
    private final String saida = Topicos.topico("F8_SAIDA", Topicos.PRONTOS_A_PUBLICAR);

    @Override
    public void configure() {
        errorHandler(noErrorHandler());

        from(Topicos.consumir(entrada, "mapq-auditoria")).routeId("F8-auditar")
                .setProperty("original", body())
                .doTry()
                    .unmarshal().json(JsonLibrary.Jackson, ProntoAPublicar.class)
                    .process(this::auditar)
                    .setProperty("topicoDestino", constant(saida))
                .doCatch(Exception.class)
                    .process(this::rejeitar)
                .end()
                .process(Topicos::prepararEnvio)
                .marshal().json()
                .toD("kafka:${exchangeProperty.topicoDestino}?brokers={{kafka.brokers}}&requestRequiredAcks=all");
    }

    private void auditar(Exchange e) {
        ProntoAPublicar p = e.getIn().getBody(ProntoAPublicar.class);
        LOG.info("F8 Auditar - AUDITORIA envio {} dataset {}: selo {}, pontuação {}, indicação NAP {}", p.id(), p.dataset(),
                p.selo(), p.pontuacao(), p.indicacaoNap());
    }

    private void rejeitar(Exchange e) {
        Throwable causa = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
        String motivo = causa == null ? "erro desconhecido" : causa.getClass().getSimpleName() + ": " + causa.getMessage();
        LOG.warn("Mensagem do tópico {} posta nos rejeitados: {}", entrada, motivo);
        e.setProperty("topicoDestino", Topicos.rejeitados());
        e.getIn().setBody(MensagemRejeitada.de(entrada, "F8 Auditar", motivo, e.getProperty("original", String.class)));
    }
}
