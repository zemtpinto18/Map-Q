package pt.uminho.mapq.avaliacao;

/**
 * Uma falha encontrada por uma verificação. Guardada nos {UC2.1.d} Resultados de qualidade, que só são
 * acrescentados e nunca alterados (DC8).
 *
 * @param dimensao  dimensão de qualidade (UC2.1 a UC2.5)
 * @param regra     código da regra (ex.: C02, K04)
 * @param gravidade Bloqueante, Importante ou Aviso (M1, Tabela 26)
 * @param ficheiro  ficheiro onde foi encontrada (pode ser vazio)
 * @param linha     linha do ficheiro (0 quando não se aplica)
 * @param mensagem  explicação para o publicador (UC6.1)
 */
public record Falha(Dimensao dimensao, String regra, Gravidade gravidade, String ficheiro, int linha, String mensagem) {

    /**
     * As seis dimensões de qualidade da RN11. As cinco primeiras são verificadas em cada envio (UC2.1 a UC2.5);
     * a regularidade de envio não vem de uma verificação do ficheiro, é calculada pelo Classificador a partir do
     * histórico de envios do dataset (UC2.6.1, passo 3).
     */
    public enum Dimensao {
        COMPLETUDE("UC2.1"), VALORES("UC2.2"), ATUALIDADE("UC2.3"), CONSISTENCIA("UC2.4"), CONFORMIDADE("UC2.5"),
        REGULARIDADE("UC2.6.1");

        private final String casoDeUso;

        Dimensao(String casoDeUso) {
            this.casoDeUso = casoDeUso;
        }

        public String casoDeUso() {
            return casoDeUso;
        }
    }

    /** Gravidade de uma falha, como no M1 (Tabela 26 e glossário). */
    public enum Gravidade {
        /** O dataset não pode ser usado: o envio é rejeitado (RN05). */
        BLOQUEANTE,
        /** O dataset é utilizável, mas com problemas relevantes: selo Fraco (RN04). */
        IMPORTANTE,
        /** Problema menor: selo Aceitável (RN03). */
        AVISO
    }

    public static Falha bloqueante(Dimensao d, String regra, String ficheiro, String mensagem) {
        return new Falha(d, regra, Gravidade.BLOQUEANTE, ficheiro, 0, mensagem);
    }

    public static Falha importante(Dimensao d, String regra, String ficheiro, int linha, String mensagem) {
        return new Falha(d, regra, Gravidade.IMPORTANTE, ficheiro, linha, mensagem);
    }

    public static Falha aviso(Dimensao d, String regra, String ficheiro, int linha, String mensagem) {
        return new Falha(d, regra, Gravidade.AVISO, ficheiro, linha, mensagem);
    }
}
