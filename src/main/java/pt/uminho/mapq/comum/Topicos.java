package pt.uminho.mapq.comum;

import org.apache.camel.Exchange;
import org.apache.camel.component.kafka.KafkaConstants;

import pt.uminho.mapq.comum.Mensagens.Mensagem;

/**
 * Os tópicos Kafka do C1 usados pelo código (M2, Tabela 28 e cluster Kafka da vista física) e a forma de os ler e escrever. São os pipes do pipeline.
 */
public final class Topicos {

    public static final String ENVIOS = "envios";
    public static final String VALIDADOS = "validados";
    public static final String PRONTOS_A_PUBLICAR = "prontos-a-publicar";
    public static final String FALHAS = "falhas";
    /** Mensagens que nenhum filter consegue ler, com o motivo (DC6); guardadas 30 dias, sem tratamento automático. */
    public static final String REJEITADOS = "rejeitados";

    private Topicos() {
    }

    /**
     * Consumidor de um tópico. Todas as réplicas de um nó usam o mesmo grupo, por isso cada mensagem é tratada
     * por uma só réplica (DC9). Com breakOnFirstError, uma mensagem cujo tratamento falha não é dada como lida e
     * volta a ser tratada, e nenhum envio se perde (RNF05). Isto só deve acontecer com falhas passageiras (base de
     * dados, armazenamento ou Kafka em baixo): cada rota trata as falhas permanentes (uma mensagem ilegível, um
     * ficheiro que rebenta o validador) e dá a mensagem como lida, para não parar as seguintes (RNF19). Ver
     * {@link ErrosPassageiros}.
     */
    public static String consumir(String topico, String grupo) {
        return consumir(topico, grupo, "maxPollRecords=5");
    }

    /** Consumidor com opções extra do Kafka (ex.: mais tempo entre leituras, para as novas tentativas da DC7). */
    public static String consumir(String topico, String grupo, String opcoes) {
        return "kafka:" + topico + "?brokers={{kafka.brokers}}&groupId=" + grupo
                + "&autoOffsetReset=earliest&breakOnFirstError=true&" + opcoes;
    }

    /** Produtor: só dá a mensagem como entregue depois de todas as réplicas do tópico a terem (acks=all). */
    public static String produzir(String topico) {
        return "kafka:" + topico + "?brokers={{kafka.brokers}}&requestRequiredAcks=all";
    }

    /**
     * Prepara uma mensagem para um tópico: tira os cabeçalhos que vêm de trás (HTTP, Kafka de origem), que não
     * devem passar para o tópico seguinte, e usa o dataset como chave (mantém a ordem dos envios de um dataset).
     */
    public static void prepararEnvio(Exchange e) {
        Mensagem m = e.getIn().getBody(Mensagem.class);
        e.getIn().removeHeaders("*");
        e.getIn().setHeader(KafkaConstants.KEY, m.chave());
    }
}
