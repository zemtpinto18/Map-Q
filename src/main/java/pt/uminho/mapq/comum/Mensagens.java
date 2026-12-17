package pt.uminho.mapq.comum;

import java.time.Instant;
import java.util.List;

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

    /**
     * Tópico envios: F1 Receber ficheiro → F3 Validar (S1, mensagem 8). Versão 2: leva também os intervalos, em dias,
     * entre os envios anteriores do dataset (o mais recente primeiro), para a F4 calcular a regularidade (RN08) sem
     * ler o Arquivo de envios, que é da F1.
     */
    public record EnvioRegistado(String tipo, int versao, String id, String fonte, String dataset, String formato,
                                 String referencia, String nomeFicheiro, String recebidoEm, List<Integer> intervalos)
            implements Mensagem {
        public static EnvioRegistado de(String id, String fonte, String dataset, Formato formato, String referencia,
                                        String nomeFicheiro, List<Integer> intervalos) {
            return new EnvioRegistado("envioRegistado", 2, id, fonte, dataset, formato.name(), referencia, nomeFicheiro,
                    Instant.now().toString(), intervalos);
        }
    }

    /**
     * Uma regra que falhou num envio, com o número de ocorrências e um exemplo. A F4 só precisa disto para
     * calcular a pontuação e o selo, porque a pontuação conta regras e não ocorrências (RN11).
     */
    public record RegraEmFalha(String regra, String dimensao, String gravidade, int ocorrencias, String exemplo) {
    }

    /**
     * Tópico validados: F3 Validar → F4 Classificar (S1, mensagem 13). Versão 2: leva as regras que falharam
     * (regrasEmFalha), o instante da receção e os intervalos da regularidade, para a F4 não ler da base de dados o
     * que a F3 escreveu (os filters só comunicam pelos tópicos). As ocorrências completas, com ficheiro e linha,
     * ficam nos Resultados de qualidade, para o relatório do envio.
     */
    public record ValidacaoConcluida(String tipo, int versao, String id, String fonte, String dataset, String formato,
                                     String referencia, String versaoRegras, int falhas, boolean bloqueante,
                                     List<RegraEmFalha> regrasEmFalha, String recebidoEm, List<Integer> intervalos,
                                     String concluidaEm) implements Mensagem {
        public static ValidacaoConcluida de(EnvioRegistado e, String versaoRegras, int falhas, boolean bloqueante,
                                            List<RegraEmFalha> regrasEmFalha) {
            return new ValidacaoConcluida("validacaoConcluida", 2, e.id(), e.fonte(), e.dataset(), e.formato(),
                    e.referencia(), versaoRegras, falhas, bloqueante, regrasEmFalha, e.recebidoEm(),
                    e.intervalos() == null ? List.of() : e.intervalos(), Instant.now().toString());
        }
    }

    /** Tópico prontos-a-publicar: F4 Classificar → F5 Publicar (S2, mensagem 13). */
    /**
     * Versão 2: acrescenta recebidoEm, de que a F5 precisa para abrir e resolver o alerta de uma publicação cancelada
     * (o Registo de alertas ordena os alertas pela receção do envio). O prazo de publicação conta desde classificadoEm.
     */
    public record ProntoAPublicar(String tipo, int versao, String id, String fonte, String dataset, String formato,
                                  String referencia, int pontuacao, String selo, boolean indicacaoNap,
                                  String classificadoEm, String recebidoEm) implements Mensagem {
        public static ProntoAPublicar de(ValidacaoConcluida v, int pontuacao, String selo, boolean nap) {
            return new ProntoAPublicar("prontoAPublicar", 2, v.id(), v.fonte(), v.dataset(), v.formato(), v.referencia(),
                    pontuacao, selo, nap, Instant.now().toString(), v.recebidoEm());
        }
    }

    /**
     * Problemas que chegam ao Gestor de alertas pelo tópico falhas (UC5.0). Os três primeiros são o ponto de extensão
     * "Falha de validação" do UC2.6.1 e o quarto é o aviso preventivo da RN10, todos da F4; o último vem da F5, quando
     * o Portal MAP não responde dentro do prazo.
     */
    public enum Problema {
        /** RN05: falha bloqueante, o envio é rejeitado e não é publicado. */
        ENVIO_REJEITADO("Bloqueante"),
        /** RN04 e RN06: publicado com selo Fraco, sem indicação para o NAP. */
        SELO_FRACO("Importante"),
        /** RN01 e RN06: publicado com selo Desatualizado, sem indicação para o NAP. */
        SELO_DESATUALIZADO("Importante"),
        /** RN10: o calendário expira nos próximos dias. */
        VALIDADE_A_EXPIRAR("Aviso"),
        /** O Portal MAP não respondeu dentro do prazo: a F5 cancelou a publicação e o envio tem de ser repetido. */
        PUBLICACAO_CANCELADA("Importante");

        private final String gravidade;

        Problema(String gravidade) {
            this.gravidade = gravidade;
        }

        /** Gravidade do alerta (UC5.1, passo 2). */
        public String gravidade() {
            return gravidade;
        }
    }

    /**
     * Tópico falhas: F4 Classificar → F6 Gerar alerta (DC6); também F5 Publicar, quando cancela uma publicação. No C2
     * também F3 e o Monitor (M2, Tabela 34).
     */
    public record FalhaDeQualidade(String tipo, int versao, String id, String fonte, String dataset, String problema,
                                   String motivo, boolean bloqueante, String selo, String recebidoEm, String detetadaEm)
            implements Mensagem {

        public static FalhaDeQualidade rejeitado(ValidacaoConcluida v, String motivo) {
            return new FalhaDeQualidade("falhaDeQualidade", 3, v.id(), v.fonte(), v.dataset(),
                    Problema.ENVIO_REJEITADO.name(), motivo, true, null, v.recebidoEm(), Instant.now().toString());
        }

        public static FalhaDeQualidade seloComAviso(ValidacaoConcluida v, String selo, boolean desatualizado,
                                                    int pontuacao) {
            Problema p = desatualizado ? Problema.SELO_DESATUALIZADO : Problema.SELO_FRACO;
            String motivo = "Publicado com selo " + selo + " (pontuação " + pontuacao + ") e sem indicação para o NAP"
                    + (desatualizado ? ": o calendário já expirou (RN01, RN06)." : ": há falhas Importantes (RN04, RN06).");
            return new FalhaDeQualidade("falhaDeQualidade", 3, v.id(), v.fonte(), v.dataset(), p.name(), motivo,
                    false, selo, v.recebidoEm(), Instant.now().toString());
        }

        public static FalhaDeQualidade validadeAExpirar(ValidacaoConcluida v, String motivo) {
            return new FalhaDeQualidade("falhaDeQualidade", 3, v.id(), v.fonte(), v.dataset(),
                    Problema.VALIDADE_A_EXPIRAR.name(), motivo + " Envie uma nova versão a tempo (RN10).", false, null,
                    v.recebidoEm(), Instant.now().toString());
        }

        /** F5: o Portal MAP não respondeu dentro do prazo e a publicação foi cancelada. */
        public static FalhaDeQualidade publicacaoCancelada(ProntoAPublicar p, String motivo) {
            return new FalhaDeQualidade("falhaDeQualidade", 3, p.id(), p.fonte(), p.dataset(),
                    Problema.PUBLICACAO_CANCELADA.name(), motivo, false, p.selo(), p.recebidoEm(),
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
     * Tópico falhas: F4 Classificar → F6 Gerar alerta (UC7.3); também F5 Publicar, depois de publicar. Um envio sem
     * os problemas indicados em tipos resolve os alertas abertos desses tipos no dataset, abertos por envios recebidos
     * antes dele. Quem escreve no Registo de alertas é só a F6: a F4 e a F5 apenas dizem, por mensagem, o que deixou
     * de se verificar.
     */
    public record ResolucaoDeAlertas(String tipo, int versao, String id, String fonte, String dataset,
                                     List<String> tipos, String recebidoEm, String classificadoEm) implements Mensagem {
        public static ResolucaoDeAlertas de(ValidacaoConcluida v, List<String> tipos) {
            return new ResolucaoDeAlertas("resolucaoDeAlertas", 1, v.id(), v.fonte(), v.dataset(), tipos,
                    v.recebidoEm(), Instant.now().toString());
        }

        /** F5: um envio publicado resolve o alerta de uma publicação cancelada antes, do mesmo dataset. */
        public static ResolucaoDeAlertas publicado(ProntoAPublicar p) {
            return new ResolucaoDeAlertas("resolucaoDeAlertas", 1, p.id(), p.fonte(), p.dataset(),
                    List.of(Problema.PUBLICACAO_CANCELADA.name()), p.recebidoEm(), p.classificadoEm());
        }
    }

    /**
     * Tópico avisos: F6 Gerar alerta → F7 Notificar (UC5.1 → UC5.2). Um alerta novo, que tem de ser avisado ao
     * publicador. No M2 (Tabela 33) esta passagem era uma fila em memória dentro do nó de alertas; passou a tópico
     * para a F7 ser um filter autónomo, que só comunica por tópicos, e para nenhum aviso se perder se o nó parar.
     */
    public record AlertaAberto(String tipo, int versao, long alertaId, String id, String fonte, String dataset,
                               String problema, String motivo, String criadoEm) implements Mensagem {
        public static AlertaAberto de(long alertaId, FalhaDeQualidade f) {
            return new AlertaAberto("alertaAberto", 1, alertaId, f.id(), f.fonte(), f.dataset(),
                    f.problemaOuDeduzido().name(), f.motivo(), Instant.now().toString());
        }

        public Problema problemaEnum() {
            return Problema.valueOf(problema);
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
