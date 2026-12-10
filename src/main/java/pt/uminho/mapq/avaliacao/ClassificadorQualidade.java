package pt.uminho.mapq.avaliacao;

import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;

/**
 * Lógica do {UC2.6.1.c} Classificador de qualidade (UC2.6.1 Calcular pontuação e selo). Não guarda estado (DC9):
 * o que precisa chega pela mensagem ou vem dos Resultados, das Regras e do Arquivo de envios.
 *
 * Segue as regras de negócio do M1 (secção 7.5), pela ordem definida lá:
 * <ol>
 *   <li>RN05: com uma falha Bloqueante, o envio é rejeitado e não recebe selo;</li>
 *   <li>RN01: se o calendário já expirou, o selo é Desatualizado, independentemente das outras falhas;</li>
 *   <li>RN04: com pelo menos uma falha Importante, o selo é Fraco;</li>
 *   <li>RN03: só com Avisos, o selo é Aceitável;</li>
 *   <li>RN02: sem falhas, o selo é Bom.</li>
 * </ol>
 * A pontuação (RN11, revista no M3) não decide o selo: a média ponderada das seis dimensões coloca o dataset
 * dentro da faixa de pontos do seu selo (por omissão Bom 90–100, Aceitável 70–89, Fraco 40–69, Desatualizado
 * 20–39). Assim, um selo melhor tem sempre mais pontos do que um pior, e dentro do mesmo selo a pontuação
 * separa os datasets melhores dos piores. A indicação para o NAP segue a RN06: só com selo Bom ou Aceitável.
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

        /** RN06: com selo Fraco ou Desatualizado o dataset é publicado, mas o publicador é avisado (UC5.0). */
        public boolean exigeAviso() {
            return this == FRACO || this == DESATUALIZADO;
        }

        /** RN06: só os selos Bom e Aceitável são indicados para o NAP. */
        public boolean indicadoParaNap() {
            return this == BOM || this == ACEITAVEL;
        }
    }

    /**
     * @param bloqueante   RN05: há uma falha bloqueante e o envio é rejeitado (sem selo)
     * @param pontuacao    pontuação global, 0 a 100, dentro da faixa do selo (RN11)
     * @param media        média ponderada das seis dimensões, 0 a 100, antes de ser posta na faixa
     * @param selo         selo atribuído (RN01 a RN04); nulo quando o envio é rejeitado
     * @param porDimensao  pontuação de cada uma das seis dimensões
     * @param indicacaoNap RN06: o dataset é indicado para envio ao NAP
     */
    public record Classificacao(boolean bloqueante, int pontuacao, int media, Selo selo,
                                Map<Dimensao, Integer> porDimensao, boolean indicacaoNap) {
    }

    /** Regra de atualidade que indica um calendário já expirado (RN01). */
    public static final String REGRA_EXPIRADO = "A01";
    /** Regra de atualidade que indica um calendário a expirar em breve (RN10). */
    public static final String REGRA_A_EXPIRAR = "A02";

    /**
     * @param falhas                 falhas das verificações UC2.1 a UC2.5
     * @param regras                 regras com que o envio foi validado
     * @param intervalos             dias entre envios seguidos do mesmo dataset, do mais recente para o mais
     *                               antigo (o primeiro é o intervalo até este envio); vazio ou nulo se é o primeiro
     */
    public Classificacao classificar(Collection<Falha> falhas, RegrasQualidade regras, List<Integer> intervalos) {
        Map<Dimensao, Integer> porDimensao = new EnumMap<>(Dimensao.class);
        boolean bloqueante = falhas.stream().anyMatch(f -> f.gravidade() == Gravidade.BLOQUEANTE);
        if (bloqueante) {
            for (Dimensao d : Dimensao.values()) {
                porDimensao.put(d, 0);
            }
            return new Classificacao(true, 0, 0, null, porDimensao, false);
        }
        boolean expirado = falhas.stream().anyMatch(f -> REGRA_EXPIRADO.equals(f.regra()));

        double soma = 0, somaPesos = 0;
        for (Dimensao d : Dimensao.values()) {
            int nota = d == Dimensao.REGULARIDADE
                    ? notaRegularidade(intervalos, regras)
                    : notaDimensao(d, falhas, regras);
            if (d == Dimensao.ATUALIDADE && expirado) {
                nota = 0; // dados que já não estão em vigor não têm atualidade nenhuma
            }
            porDimensao.put(d, nota);
            double peso = regras.pesos().getOrDefault(d, 0.0);
            soma += nota * peso;
            somaPesos += peso;
        }
        double media = somaPesos > 0 ? soma / somaPesos : 0; // RN11: média ponderada das seis dimensões

        Selo selo;
        if (expirado) {
            selo = Selo.DESATUALIZADO;                                                          // RN01
        } else if (falhas.stream().anyMatch(f -> f.gravidade() == Gravidade.IMPORTANTE)) {
            selo = Selo.FRACO;                                                                  // RN04
        } else if (!falhas.isEmpty()) {
            selo = Selo.ACEITAVEL;                                                              // RN03
        } else {
            selo = Selo.BOM;                                                                    // RN02
        }
        return new Classificacao(false, naFaixa(media, selo, regras), (int) Math.round(media), selo, porDimensao,
                selo.indicadoParaNap());
    }

    /**
     * RN11 (revista no M3): põe a média das dimensões dentro da faixa do selo. Média 100 fica no topo da faixa,
     * média 0 no fundo. Ex.: selo Fraco (40–69) com média 96 → 40 + 0,96 × 29 = 68.
     */
    static int naFaixa(double media, Selo selo, RegrasQualidade regras) {
        int[] f = regras.faixa(selo);
        return (int) Math.round(f[0] + Math.max(0, Math.min(100, media)) / 100.0 * (f[1] - f[0]));
    }

    /**
     * Nota de uma das cinco dimensões verificadas no ficheiro: começa em 100 e perde pontos por cada regra com
     * falhas (conta regras distintas, não ocorrências: 500 horários mal formatados são um só problema).
     */
    static int notaDimensao(Dimensao d, Collection<Falha> falhas, RegrasQualidade regras) {
        Set<String> importantes = new HashSet<>();
        Set<String> avisos = new HashSet<>();
        for (Falha f : falhas) {
            if (f.dimensao() != d) {
                continue;
            }
            if (f.gravidade() == Gravidade.IMPORTANTE) {
                importantes.add(f.regra());
            } else if (f.gravidade() == Gravidade.AVISO) {
                avisos.add(f.regra());
            }
        }
        return Math.max(0, 100 - importantes.size() * regras.penalizacaoImportante()
                - avisos.size() * regras.penalizacaoAviso());
    }

    /**
     * Regularidade de envio (sexta dimensão da RN11), a partir do histórico de envios do dataset (UC2.6.1, passo
     * 3): a percentagem dos últimos intervalos entre envios (por omissão 6) que ficaram dentro do prazo da RN08
     * (por omissão 30 dias). Primeiro envio: 100. Ex.: 5 de 6 intervalos a tempo → 83.
     */
    static int notaRegularidade(List<Integer> intervalos, RegrasQualidade regras) {
        if (intervalos == null || intervalos.isEmpty()) {
            return 100;
        }
        List<Integer> ultimos = intervalos.subList(0, Math.min(intervalos.size(), Math.max(1, regras.intervalosRegularidade())));
        long aTempo = ultimos.stream().filter(d -> d <= regras.diasRegularidade()).count();
        return (int) Math.round(100.0 * aTempo / ultimos.size());
    }
}
