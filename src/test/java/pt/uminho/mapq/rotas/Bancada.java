package pt.uminho.mapq.rotas;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.RoutesBuilder;
import org.apache.camel.builder.AdviceWith;
import org.apache.camel.builder.AdviceWithRouteBuilder;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.ModelCamelContext;

import pt.uminho.mapq.comum.Json;

/**
 * Bancada de ensaio de uma rota Camel, sem Kafka nem base de dados: a entrada da rota passa a ser direct:entrada e
 * cada escrita num tópico Kafka é desviada para uma lista (AdviceWith, o suporte do Camel para testar rotas com
 * endpoints simulados). Assim testa-se cada filter isolado, com mensagens válidas e inválidas.
 */
final class Bancada implements AutoCloseable {

    /** Uma mensagem que o filter escreveu: o tópico de destino e o corpo JSON. */
    record Saida(String topico, Map<String, Object> corpo) {
        String tipo() {
            return (String) corpo.get("tipo");
        }
    }

    interface Ajuste {
        void aplicar(AdviceWithRouteBuilder a) throws Exception;
    }

    private final CamelContext ctx = new DefaultCamelContext();
    private final ProducerTemplate produtor;
    final List<Saida> saidas = new CopyOnWriteArrayList<>();

    /**
     * @param rotas    o RouteBuilder do filter
     * @param rotaId   a rota cuja entrada passa a direct:entrada
     * @param topicoFixo o tópico de destino quando a rota escreve num tópico fixo (to) e não num dinâmico (toD)
     * @param outras   ids de outras rotas do mesmo RouteBuilder: as de entrada externa (HTTP, Kafka) ficam desligadas;
     *                 as internas (direct:) continuam a funcionar, com os tópicos Kafka também simulados
     */
    Bancada(RoutesBuilder rotas, String rotaId, String topicoFixo, List<String> outras, Ajuste ajuste) throws Exception {
        Properties p = new Properties();
        p.setProperty("kafka.brokers", "kafka-de-teste:9092");
        p.setProperty("ckan.url", "http://ckan-de-teste");
        ctx.getPropertiesComponent().setInitialProperties(p);
        ctx.addRoutes(rotas);
        ctx.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from("direct:saida-kafka").routeId("captura").process(e -> guardar(e, topicoFixo));
            }
        });
        AdviceWith.adviceWith(ctx, rotaId, a -> {
            a.replaceFromWith("direct:entrada");
            desviarKafka(a, rotaId);
            if (ajuste != null) {
                ajuste.aplicar(a);
            }
        });
        int i = 0;
        for (String outra : outras) {
            String desligada = "direct:desligada-" + i++;
            boolean interna = ((ModelCamelContext) ctx).getRouteDefinition(outra).getInput().getEndpointUri()
                    .startsWith("direct:");
            AdviceWith.adviceWith(ctx, outra, a -> {
                if (!interna) {
                    a.replaceFromWith(desligada);
                }
                desviarKafka(a, outra);
            });
        }
        ctx.start();
        produtor = ctx.createProducerTemplate();
    }

    /** Desvia as escritas nos tópicos Kafka da rota (se a rota escrever em algum) para a lista de saídas. */
    private void desviarKafka(AdviceWithRouteBuilder a, String rota) {
        String definicao = ((ModelCamelContext) ctx).getRouteDefinition(rota).toString();
        if (definicao.replace("From[kafka:", "").contains("kafka:")) {
            a.weaveByToUri("kafka:*").replace().to("direct:saida-kafka");
        }
    }

    @SuppressWarnings("unchecked")
    private void guardar(Exchange e, String topicoFixo) throws Exception {
        String topico = e.getProperty("topicoDestino", topicoFixo, String.class);
        String json = e.getIn().getBody(String.class);
        saidas.add(new Saida(topico, Json.MAPPER.readValue(json, Map.class)));
    }

    /** Entrega uma mensagem ao filter, como se viesse do tópico de entrada, e devolve a troca no fim. */
    Exchange enviar(Object corpo, Map<String, Object> cabecalhos) {
        return produtor.send("direct:entrada", e -> {
            e.getIn().setBody(corpo);
            if (cabecalhos != null) {
                e.getIn().setHeaders(new java.util.HashMap<>(cabecalhos));
            }
        });
    }

    Exchange enviar(Object corpo) {
        return enviar(corpo, null);
    }

    List<Saida> para(String topico) {
        List<Saida> l = new ArrayList<>();
        for (Saida s : saidas) {
            if (topico.equals(s.topico())) {
                l.add(s);
            }
        }
        return l;
    }

    @Override
    public void close() throws Exception {
        ctx.close();
    }
}
