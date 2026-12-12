package pt.uminho.mapq.comum;

import java.time.Instant;

/**
 * Esquema das mensagens que circulam nos tópicos Kafka (os pipes do pipeline). Os nomes são os dos
 * diagramas de sequência do M2 (Tabela 34). As mensagens levam a referência do ficheiro e não o ficheiro (DC4).
 * Cada mensagem tem o campo "versao", para o esquema poder evoluir sem partir quem a lê.
 */
public final class Mensagens {

    private Mensagens() {
    }

    /** O que todas as mensagens têm: a chave do registo Kafka é o dataset, para manter a ordem por dataset. */
    public interface Mensagem {
        String dataset();

        default String chave() {
            return dataset();
        }
    }

    /** Tópico envios: F1 Receber ficheiro → F3 Validar (S1, mensagem 8). */
    public record EnvioRegistado(String tipo, int versao, String id, String fonte, String dataset, String formato,
                                 String referencia, String nomeFicheiro, String recebidoEm) implements Mensagem {
        public static EnvioRegistado de(String id, String fonte, String dataset, Formato formato, String referencia,
                                        String nomeFicheiro) {
            return new EnvioRegistado("envioRegistado", 1, id, fonte, dataset, formato.name(), referencia, nomeFicheiro,
                    Instant.now().toString());
        }
    }

    /** Tópico validados: F3 Validar → F4 Classificar (S1, mensagem 13). */
    public record ValidacaoConcluida(String tipo, int versao, String id, String fonte, String dataset, String formato,
                                     String referencia, String versaoRegras, int falhas, boolean bloqueante,
                                     String concluidaEm) implements Mensagem {
        public static ValidacaoConcluida de(EnvioRegistado e, String versaoRegras, int falhas, boolean bloqueante) {
            return new ValidacaoConcluida("validacaoConcluida", 1, e.id(), e.fonte(), e.dataset(), e.formato(),
                    e.referencia(), versaoRegras, falhas, bloqueante, Instant.now().toString());
        }
    }

    /** Tópico prontos-a-publicar: F4 Classificar → F5 Publicar (S2, mensagem 13). */
    public record ProntoAPublicar(String tipo, int versao, String id, String fonte, String dataset, String formato,
                                  String referencia, int pontuacao, String selo, boolean indicacaoNap,
                                  String classificadoEm) implements Mensagem {
        public static ProntoAPublicar de(ValidacaoConcluida v, int pontuacao, String selo, boolean nap) {
            return new ProntoAPublicar("prontoAPublicar", 1, v.id(), v.fonte(), v.dataset(), v.formato(), v.referencia(),
                    pontuacao, selo, nap, Instant.now().toString());
        }
    }

    /**
     * Problemas que o Classificador entrega ao Gestor de alertas pelo tópico falhas (UC5.0). Os três primeiros são
     * o ponto de extensão "Falha de validação" do UC2.6.1; o último é o aviso preventivo da RN10.
     */
    public enum Problema {
        /** RN05: falha bloqueante, o envio é rejeitado e não é publicado. */
        ENVIO_REJEITADO("Bloqueante"),
        /** RN04 e RN06: publicado com selo Fraco, sem indicação para o NAP. */
        SELO_FRACO("Importante"),
        /** RN01 e RN06: publicado com selo Desatualizado, sem indicação para o NAP. */
        SELO_DESATUALIZADO("Importante"),
        /** RN10: o calendário expira nos próximos dias. */
        VALIDADE_A_EXPIRAR("Aviso");

        private final String gravidade;

        Problema(String gravidade) {
            this.gravidade = gravidade;
        }

        /** Gravidade do alerta (UC5.1, passo 2). */
        public String gravidade() {
            return gravidade;
        }
    }

    /** Tópico falhas: F4 Classificar → F6 Gerar alerta (DC6). No C2 também F3 e o Monitor (M2, Tabela 34). */
    public record FalhaDeQualidade(String tipo, int versao, String id, String fonte, String dataset, String problema,
                                   String motivo, boolean bloqueante, String selo, String detetadaEm) implements Mensagem {

        public static FalhaDeQualidade rejeitado(ValidacaoConcluida v, String motivo) {
            return new FalhaDeQualidade("falhaDeQualidade", 2, v.id(), v.fonte(), v.dataset(),
                    Problema.ENVIO_REJEITADO.name(), motivo, true, null, Instant.now().toString());
        }

        public static FalhaDeQualidade seloComAviso(ValidacaoConcluida v, String selo, boolean desatualizado,
                                                    int pontuacao) {
            Problema p = desatualizado ? Problema.SELO_DESATUALIZADO : Problema.SELO_FRACO;
            String motivo = "Publicado com selo " + selo + " (pontuação " + pontuacao + ") e sem indicação para o NAP"
                    + (desatualizado ? ": o calendário já expirou (RN01, RN06)." : ": há falhas Importantes (RN04, RN06).");
            return new FalhaDeQualidade("falhaDeQualidade", 2, v.id(), v.fonte(), v.dataset(), p.name(), motivo,
                    false, selo, Instant.now().toString());
        }

        public static FalhaDeQualidade validadeAExpirar(ValidacaoConcluida v, String motivo) {
            return new FalhaDeQualidade("falhaDeQualidade", 2, v.id(), v.fonte(), v.dataset(),
                    Problema.VALIDADE_A_EXPIRAR.name(), motivo + " Envie uma nova versão a tempo (RN10).", false, null,
                    Instant.now().toString());
        }

        /** O problema como enumerado (mensagens antigas, sem o campo, são tratadas pelo campo bloqueante). */
        public Problema problemaOuDeduzido() {
            if (problema != null) {
                return Problema.valueOf(problema);
            }
            return bloqueante ? Problema.ENVIO_REJEITADO : Problema.SELO_FRACO;
        }
    }

    /**
     * Tópico rejeitados (DC6, M2 Tabela 28): mensagens que nenhum filter consegue ler, com o motivo. Ficam guardadas
     * 30 dias para diagnóstico pelo administrador do sistema, sem tratamento automático.
     */
    public record MensagemRejeitada(String tipo, int versao, String topicoOrigem, String filter, String motivo,
                                    String conteudo, String rejeitadaEm) implements Mensagem {

        /** Conteúdo guardado no máximo com este tamanho, para uma mensagem enorme não encher o tópico. */
        static final int MAX_CONTEUDO = 10_000;

        public static MensagemRejeitada de(String topicoOrigem, String filter, String motivo, String conteudo) {
            String c = conteudo == null ? "" : conteudo;
            if (c.length() > MAX_CONTEUDO) {
                c = c.substring(0, MAX_CONTEUDO) + "… (cortado)";
            }
            return new MensagemRejeitada("mensagemRejeitada", 1, topicoOrigem, filter, motivo, c,
                    Instant.now().toString());
        }

        @Override
        public String dataset() {
            return null;
        }

        @Override
        public String chave() {
            return topicoOrigem;
        }
    }
}
