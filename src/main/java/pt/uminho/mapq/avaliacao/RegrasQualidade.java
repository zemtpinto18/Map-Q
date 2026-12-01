package pt.uminho.mapq.avaliacao;

import java.util.EnumMap;
import java.util.Map;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;

/**
 * Conjunto de regras ativo, lido dos {UC11.1.d} Regras de qualidade. É configuração: os filters só o leem
 * (propriedade 2 de Pipes and Filters). Cada resultado guarda a versão usada (DC8, RNF06).
 *
 * @param versao                versão do conjunto de regras
 * @param diasAvisoExpiracao    RN10: avisar quando o calendário expira nos próximos N dias
 * @param limiarBom             pontuação mínima para o selo Bom
 * @param limiarAceitavel       pontuação mínima para o selo Aceitável (abaixo disto: Fraco)
 * @param penalizacaoErro       pontos retirados à dimensão por cada regra com erros
 * @param penalizacaoAviso      pontos retirados à dimensão por cada regra com avisos
 * @param pesos                 RN11: peso de cada dimensão na pontuação global (somam 1)
 * @param maxOcorrenciasPorRegra quantas ocorrências de uma regra se guardam por envio
 */
public record RegrasQualidade(String versao, int diasAvisoExpiracao, int limiarBom, int limiarAceitavel,
                              int penalizacaoErro, int penalizacaoAviso, Map<Dimensao, Double> pesos,
                              int maxOcorrenciasPorRegra) {

    /** Valores por omissão; a confirmar com as RN do modelo de requisitos e com o cliente. */
    public static RegrasQualidade porOmissao() {
        Map<Dimensao, Double> pesos = new EnumMap<>(Dimensao.class);
        for (Dimensao d : Dimensao.values()) {
            pesos.put(d, 0.2);
        }
        return new RegrasQualidade("2026.1", 7, 85, 60, 25, 5, pesos, 50);
    }
}
