package pt.uminho.mapq.comum;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.sql.SQLException;

import com.fasterxml.jackson.core.JsonProcessingException;

/**
 * Separa as falhas passageiras das permanentes, para as rotas que leem dos tópicos.
 *
 * <ul>
 *   <li><b>Passageiras</b>: a base de dados, o armazenamento de objetos, o Kafka ou outro nó do MAP-Q não
 *   respondem. A mensagem não é dada como lida e é tratada de novo mais tarde, até o serviço voltar (RNF05).</li>
 *   <li><b>Permanentes</b>: tudo o resto (uma mensagem que não se consegue ler, um ficheiro que já não está no
 *   armazenamento, um erro no código de um validador). Tentar de novo dava o mesmo resultado e parava as
 *   mensagens seguintes da partição, por isso a rota trata-a de vez (rejeita o envio ou põe a mensagem nos
 *   rejeitados) e segue (RNF19, DC6).</li>
 * </ul>
 */
public final class ErrosPassageiros {

    /** Subclasses de IOException que são permanentes: tentar de novo dá sempre o mesmo resultado. */
    private static final java.util.List<Class<? extends Throwable>> PERMANENTES = java.util.List.of(
            JsonProcessingException.class, NoSuchFileException.class);

    private ErrosPassageiros() {
    }

    /** Espera antes de devolver ao tópico uma mensagem que falhou por um serviço em baixo (ESPERA_FALHA_MS). */
    public static final long ESPERA_MS = Long.parseLong(Config.env("ESPERA_FALHA_MS", "2000"));

    /**
     * Diz se a falha (ou uma das suas causas) é passageira: base de dados (SQLException de ligação), ligação de rede a
     * outro serviço (IOException: armazenamento e pedidos HTTP a outros nós) ou Kafka temporariamente indisponível.
     */
    public static boolean passageira(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            for (Class<? extends Throwable> p : PERMANENTES) {
                if (p.isInstance(c)) {
                    return false;
                }
            }
            if (c instanceof SQLException sql) {
                return ligacaoEmBaixo(sql);
            }
            if (c instanceof IOException || c instanceof org.apache.kafka.common.errors.RetriableException) {
                return true;
            }
        }
        return false;
    }

    /**
     * Na base de dados, só são passageiras as falhas de ligação ou de recursos (classes SQLSTATE 08, 53, 57 e 40).
     * Uma violação de restrição ou um erro de dados (por exemplo, o gatilho da DC8) dá sempre o mesmo resultado.
     */
    static boolean ligacaoEmBaixo(SQLException e) {
        String estado = e.getSQLState();
        return estado == null || estado.startsWith("08") || estado.startsWith("53") || estado.startsWith("57")
                || estado.startsWith("40");
    }
}
