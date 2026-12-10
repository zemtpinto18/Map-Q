package pt.uminho.mapq.avaliacao;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Selo;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;

/**
 * Conjunto de regras ativo, lido dos {UC11.1.d} Regras de qualidade. É configuração: os filters só o leem
 * (propriedade 2 de Pipes and Filters). Cada resultado guarda a versão usada (DC8, RNF06, RFT04). Uma versão
 * nova é criada pelo Gestor do Pentágono no ecrã de configuração (UC11.2, UC11.3) e só vale para os envios
 * seguintes.
 *
 * O selo não depende destes valores: segue as RN01 a RN05 (M1, secção 7.5). Estes valores servem a pontuação
 * (RN11, revista no M3: a média ponderada das dimensões coloca o dataset dentro da faixa do seu selo) e os
 * prazos das RN08 e RN10.
 *
 * @param versao                 versão do conjunto de regras
 * @param diasAvisoExpiracao     RN10: aviso preventivo quando o calendário expira nos próximos N dias
 * @param diasRegularidade       RN08: intervalo máximo entre envios de um dataset de ficheiros
 * @param intervalosRegularidade quantos intervalos entre envios (os mais recentes) entram na regularidade
 * @param penalizacaoImportante  pontos retirados à dimensão por cada regra com falhas Importantes
 * @param penalizacaoAviso       pontos retirados à dimensão por cada regra com Avisos
 * @param pesos                  RN11: peso de cada uma das seis dimensões na média (somam 1)
 * @param minimoBom              faixa do selo Bom: de minimoBom a 100
 * @param minimoAceitavel        faixa do selo Aceitável: de minimoAceitavel a minimoBom − 1
 * @param minimoFraco            faixa do selo Fraco: de minimoFraco a minimoAceitavel − 1
 * @param minimoDesatualizado    faixa do selo Desatualizado: de minimoDesatualizado a minimoFraco − 1
 * @param maxOcorrenciasPorRegra quantas ocorrências de uma regra se guardam por envio
 * @param regrasDesligadas       UC11.4: códigos das regras de validação que o gestor desligou (deixam de ser
 *                               verificadas a partir do envio seguinte; as obrigatórias nunca se desligam)
 */
public record RegrasQualidade(String versao, int diasAvisoExpiracao, int diasRegularidade, int intervalosRegularidade,
                              int penalizacaoImportante, int penalizacaoAviso, Map<Dimensao, Double> pesos,
                              int minimoBom, int minimoAceitavel, int minimoFraco, int minimoDesatualizado,
                              int maxOcorrenciasPorRegra, Set<String> regrasDesligadas) {

    public RegrasQualidade {
        regrasDesligadas = regrasDesligadas == null ? Set.of() : Set.copyOf(new TreeSet<>(regrasDesligadas));
    }

    /** Sem regras desligadas. */
    public RegrasQualidade(String versao, int diasAvisoExpiracao, int diasRegularidade, int intervalosRegularidade,
                           int penalizacaoImportante, int penalizacaoAviso, Map<Dimensao, Double> pesos,
                           int minimoBom, int minimoAceitavel, int minimoFraco, int minimoDesatualizado,
                           int maxOcorrenciasPorRegra) {
        this(versao, diasAvisoExpiracao, diasRegularidade, intervalosRegularidade, penalizacaoImportante,
                penalizacaoAviso, pesos, minimoBom, minimoAceitavel, minimoFraco, minimoDesatualizado,
                maxOcorrenciasPorRegra, Set.of());
    }

    /**
     * UC11.4: se a regra com este código é verificada. Uma regra obrigatória (do standard do formato ou de uma
     * regra de negócio) é sempre verificada, mesmo que apareça como desligada.
     */
    public boolean verifica(String codigo) {
        return !regrasDesligadas.contains(codigo) || CatalogoRegras.obrigatoria(codigo);
    }

    /** As falhas das regras que estão ligadas (UC11.4). */
    public List<Falha> soLigadas(List<Falha> falhas) {
        if (regrasDesligadas.isEmpty()) {
            return falhas;
        }
        return falhas.stream().filter(f -> verifica(f.regra())).toList();
    }

    /** Valores por omissão (M1: RN08 30 dias, RN10 7 dias, RN11 pesos iguais); a confirmar com o cliente. */
    public static RegrasQualidade porOmissao() {
        Map<Dimensao, Double> pesos = new EnumMap<>(Dimensao.class);
        for (Dimensao d : Dimensao.values()) {
            pesos.put(d, 1.0 / Dimensao.values().length);
        }
        return new RegrasQualidade("2026.3", 7, 30, 6, 25, 5, pesos, 90, 70, 40, 20, 50);
    }

    /** Pontuação mínima e máxima da faixa de um selo. */
    public int[] faixa(Selo selo) {
        return switch (selo) {
            case BOM -> new int[] {minimoBom, 100};
            case ACEITAVEL -> new int[] {minimoAceitavel, minimoBom - 1};
            case FRACO -> new int[] {minimoFraco, minimoAceitavel - 1};
            case DESATUALIZADO -> new int[] {minimoDesatualizado, minimoFraco - 1};
        };
    }

    /**
     * UC11.3, passo 3 e fluxo 3a: os critérios têm de ser coerentes entre si antes de se guardarem. Devolve a
     * lista de problemas (vazia se está tudo bem), escritos para o Gestor do Pentágono.
     */
    public List<String> problemas() {
        List<String> p = new ArrayList<>();
        if (diasRegularidade < 1) {
            p.add("O intervalo máximo entre envios (RN08) tem de ser pelo menos 1 dia.");
        }
        if (diasAvisoExpiracao < 0) {
            p.add("O aviso antes de expirar (RN10) não pode ser negativo.");
        }
        if (intervalosRegularidade < 1 || intervalosRegularidade > 24) {
            p.add("O número de intervalos da regularidade tem de estar entre 1 e 24.");
        }
        if (penalizacaoImportante < 0 || penalizacaoImportante > 100 || penalizacaoAviso < 0 || penalizacaoAviso > 100) {
            p.add("As penalizações têm de estar entre 0 e 100 pontos.");
        }
        if (penalizacaoAviso > penalizacaoImportante) {
            p.add("Um Aviso não pode custar mais pontos do que uma falha Importante.");
        }
        double soma = 0;
        for (Dimensao d : Dimensao.values()) {
            double w = pesos.getOrDefault(d, 0.0);
            if (w < 0) {
                p.add("Os pesos não podem ser negativos.");
                break;
            }
            soma += w;
        }
        if (Math.abs(soma - 1.0) > 0.006) { // tolerância para arredondamentos (ex.: 6 × 16,7 %)
            p.add("Os pesos das seis dimensões têm de somar 100 % (somam " + Math.round(soma * 100) + " %).");
        }
        if (!(minimoBom <= 100 && minimoBom > minimoAceitavel && minimoAceitavel > minimoFraco
                && minimoFraco > minimoDesatualizado && minimoDesatualizado >= 0)) {
            p.add("As faixas não são coerentes: tem de ser 100 ≥ Bom > Aceitável > Fraco > Desatualizado ≥ 0, "
                    + "para um selo melhor ter sempre mais pontos do que um pior.");
        }
        for (String codigo : regrasDesligadas) { // UC11.4, fluxo 2a
            if (CatalogoRegras.regra(codigo).isEmpty()) {
                p.add("A regra " + codigo + " não existe.");
            } else if (CatalogoRegras.obrigatoria(codigo)) {
                p.add("A regra " + codigo + " não se pode desligar: "
                        + CatalogoRegras.regra(codigo).get().obrigatoria().toLowerCase() + ".");
            }
        }
        return p;
    }
}
