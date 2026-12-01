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

    /** Tópico falhas: F3, F4 (e o Monitor, no C2) → F6 Gerar alerta (DC6). */
    public record FalhaDeQualidade(String tipo, int versao, String id, String fonte, String dataset, String motivo,
                                   boolean bloqueante, String selo, String detetadaEm) implements Mensagem {
        public static FalhaDeQualidade bloqueante(ValidacaoConcluida v, String motivo) {
            return new FalhaDeQualidade("falhaDeQualidade", 1, v.id(), v.fonte(), v.dataset(), motivo, true, null,
                    Instant.now().toString());
        }

        public static FalhaDeQualidade seloComAviso(ValidacaoConcluida v, String selo, int pontuacao) {
            return new FalhaDeQualidade("falhaDeQualidade", 1, v.id(), v.fonte(), v.dataset(),
                    "Publicado com selo " + selo + " (pontuação " + pontuacao + "): convém corrigir as falhas (RN06)",
                    false, selo, Instant.now().toString());
        }
    }
}
