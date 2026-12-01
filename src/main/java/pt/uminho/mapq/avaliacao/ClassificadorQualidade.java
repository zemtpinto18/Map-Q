package pt.uminho.mapq.avaliacao;

import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;

/**
 * Lógica do {UC2.6.1.c} Classificador de qualidade: transforma as falhas de um envio em pontuação (0 a 100)
 * e selo. Não guarda estado (DC9); o que precisa chega pela mensagem ou vem dos Resultados e das Regras.
 */
public final class ClassificadorQualidade {

    public enum Selo {
        BOM("Bom"), ACEITAVEL("Aceitável"), FRACO("Fraco"), DESATUALIZADO("Desatualizado");

        private final String descricao;

        Selo(String descricao) {
            this.descricao = descricao;
        }

        public String descricao() {
            return descricao;
        }

        /** RN06: com selo Fraco ou Desatualizado o dataset é publicado, mas o publicador é avisado. */
        public boolean exigeAviso() {
            return this == FRACO || this == DESATUALIZADO;
        }
    }

    /**
     * @param bloqueante  RN05: há uma falha bloqueante e o envio é rejeitado (sem selo nem pontuação)
     * @param pontuacao   pontuação global, 0 a 100 (RN11)
     * @param selo        selo atribuído; nulo quando o envio é rejeitado
     * @param porDimensao pontuação de cada dimensão
     */
    public record Classificacao(boolean bloqueante, int pontuacao, Selo selo, Map<Dimensao, Integer> porDimensao) {
    }

    /** Regra de atualidade que indica um calendário já expirado (RN01). */
    public static final String REGRA_EXPIRADO = "A01";

    public Classificacao classificar(Collection<Falha> falhas, RegrasQualidade regras) {
        boolean bloqueante = falhas.stream().anyMatch(f -> f.gravidade() == Gravidade.BLOQUEANTE);
        Map<Dimensao, Integer> porDimensao = new EnumMap<>(Dimensao.class);
        if (bloqueante) {
            for (Dimensao d : Dimensao.values()) {
                porDimensao.put(d, 0);
            }
            return new Classificacao(true, 0, null, porDimensao);
        }
        double global = 0;
        for (Dimensao d : Dimensao.values()) {
            // a penalização conta regras distintas, não ocorrências: 500 horários mal formatados são um só problema
            Set<String> regrasErro = new HashSet<>();
            Set<String> regrasAviso = new HashSet<>();
            for (Falha f : falhas) {
                if (f.dimensao() != d) {
                    continue;
                }
                if (f.gravidade() == Gravidade.ERRO) {
                    regrasErro.add(f.regra());
                } else if (f.gravidade() == Gravidade.AVISO) {
                    regrasAviso.add(f.regra());
                }
            }
            int nota = Math.max(0, 100 - regrasErro.size() * regras.penalizacaoErro()
                    - regrasAviso.size() * regras.penalizacaoAviso());
            porDimensao.put(d, nota);
            global += nota * regras.pesos().getOrDefault(d, 0.0);
        }
        int pontuacao = (int) Math.round(global);
        boolean expirado = falhas.stream().anyMatch(f -> REGRA_EXPIRADO.equals(f.regra()));
        Selo selo;
        if (expirado) {
            selo = Selo.DESATUALIZADO;
        } else if (pontuacao >= regras.limiarBom()) {
            selo = Selo.BOM;
        } else if (pontuacao >= regras.limiarAceitavel()) {
            selo = Selo.ACEITAVEL;
        } else {
            selo = Selo.FRACO;
        }
        return new Classificacao(false, pontuacao, selo, porDimensao);
    }
}
