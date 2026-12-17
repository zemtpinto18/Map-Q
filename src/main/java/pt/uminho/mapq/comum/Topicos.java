package pt.uminho.mapq.comum;

import org.apache.camel.Exchange;
import org.apache.camel.component.kafka.KafkaConstants;

import pt.uminho.mapq.comum.Mensagens.Mensagem;

/**
 * Os tópicos Kafka do C1 (M2, Tabela 28 e cluster Kafka da vista física) e a forma de os ler e escrever. São os pipes
 * do pipeline. Os nomes abaixo são só os valores por omissão: o tópico de onde cada filter lê e para onde escreve vem
 * da configuração (variáveis TOPICO_*, no docker-compose.yml), para o pipeline se poder recombinar (inserir, retirar
 * ou trocar um filter) sem alterar o código dos outros filters.
 */
public final class Topicos {

    public static final String ENVIOS = "envios";
    public static final String VALIDADOS = "validados";
    public static final String PRONTOS_A_PUBLICAR = "prontos-a-publicar";
    public static final String FALHAS = "falhas";
    /** Alertas novos a avisar ao publicador: F6 Gerar alerta → F7 Notificar. */
    public static final String AVISOS = "avisos";
    /** Mensagens que nenhum filter consegue ler, com o motivo (DC6); guardadas 30 dias, sem tratamento automático. */
    public static final String REJEITADOS = "rejeitados";

    /** Mensagens lidas de cada vez por um consumidor (KAFKA_MAX_POLL_RECORDS). */
    private static final String MAX_POLL = Config.env("KAFKA_MAX_POLL_RECORDS", "5");

    private Topicos() {
    }

    /**
     * O tópico com um papel no pipeline, por exemplo "F4_SAIDA" (o tópico para onde a F4 escreve), lido da variável
     * TOPICO_F4_SAIDA; sem a variável, o nome do M2.
     */
    public static String topico(String papel, String omissao) {
        return Config.env("TOPICO_" + papel, omissao);
    }

    /** O canal das mensagens que nenhum filter consegue ler (DC6), lido da variável TOPICO_REJEITADOS. */
    public static String rejeitados() {
        return topico("REJEITADOS", REJEITADOS);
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
        return consumir(topico, grupo, "maxPollRecords=" + MAX_POLL);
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
