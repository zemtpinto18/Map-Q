package pt.uminho.mapq.avaliacao;

import java.util.EnumMap;
import java.util.Map;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;

/**
 * Conjunto de regras ativo, lido dos {UC11.1.d} Regras de qualidade. É configuração: os filters só o leem
 * (propriedade 2 de Pipes and Filters). Cada resultado guarda a versão usada (DC8, RNF06, RFT04).
 *
 * O selo não depende destes valores: segue as RN01 a RN05 (M1, secção 7.5). Estes valores só servem para a
 * pontuação (RN11) e para os prazos das RN08 e RN10.
 *
 * @param versao                 versão do conjunto de regras
 * @param diasAvisoExpiracao     RN10: aviso preventivo quando o calendário expira nos próximos N dias
 * @param diasRegularidade       RN08: intervalo máximo entre envios de um dataset de ficheiros
 * @param penalizacaoImportante  pontos retirados à dimensão por cada regra com falhas Importantes
 * @param penalizacaoAviso       pontos retirados à dimensão por cada regra com Avisos
 * @param pesos                  RN11: peso de cada uma das seis dimensões na pontuação global (somam 1)
 * @param maxOcorrenciasPorRegra quantas ocorrências de uma regra se guardam por envio
 */
public record RegrasQualidade(String versao, int diasAvisoExpiracao, int diasRegularidade, int penalizacaoImportante,
                              int penalizacaoAviso, Map<Dimensao, Double> pesos, int maxOcorrenciasPorRegra) {

    /** Valores por omissão (M1: RN08 30 dias, RN10 7 dias, RN11 pesos iguais); a confirmar com o cliente. */
    public static RegrasQualidade porOmissao() {
        Map<Dimensao, Double> pesos = new EnumMap<>(Dimensao.class);
        for (Dimensao d : Dimensao.values()) {
            pesos.put(d, 1.0 / Dimensao.values().length);
        }
        return new RegrasQualidade("2026.2", 7, 30, 25, 5, pesos, 50);
    }
}
