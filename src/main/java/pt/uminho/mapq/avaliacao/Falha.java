package pt.uminho.mapq.avaliacao;

/**
 * Uma falha encontrada por uma verificação. Guardada nos {UC2.1.d} Resultados de qualidade, que só são
 * acrescentados e nunca alterados (DC8).
 *
 * @param dimensao  dimensão de qualidade (UC2.1 a UC2.5)
 * @param regra     código da regra (ex.: C02, K04)
 * @param gravidade BLOQUEANTE, ERRO ou AVISO
 * @param ficheiro  ficheiro onde foi encontrada (pode ser vazio)
 * @param linha     linha do ficheiro (0 quando não se aplica)
 * @param mensagem  explicação para o publicador (UC6.1)
 */
public record Falha(Dimensao dimensao, String regra, Gravidade gravidade, String ficheiro, int linha, String mensagem) {

    public enum Dimensao {
        COMPLETUDE("UC2.1"), VALORES("UC2.2"), ATUALIDADE("UC2.3"), CONSISTENCIA("UC2.4"), CONFORMIDADE("UC2.5");

        private final String casoDeUso;

        Dimensao(String casoDeUso) {
            this.casoDeUso = casoDeUso;
        }

        public String casoDeUso() {
            return casoDeUso;
        }
    }

    public enum Gravidade {
        /** Impede a publicação: o envio é rejeitado (RN05). */
        BLOQUEANTE,
        /** Baixa a pontuação da dimensão. */
        ERRO,
        /** Fica no relatório e baixa pouco a pontuação. */
        AVISO
    }

    public static Falha bloqueante(Dimensao d, String regra, String ficheiro, String mensagem) {
        return new Falha(d, regra, Gravidade.BLOQUEANTE, ficheiro, 0, mensagem);
    }

    public static Falha erro(Dimensao d, String regra, String ficheiro, int linha, String mensagem) {
        return new Falha(d, regra, Gravidade.ERRO, ficheiro, linha, mensagem);
    }

    public static Falha aviso(Dimensao d, String regra, String ficheiro, int linha, String mensagem) {
        return new Falha(d, regra, Gravidade.AVISO, ficheiro, linha, mensagem);
    }
}
