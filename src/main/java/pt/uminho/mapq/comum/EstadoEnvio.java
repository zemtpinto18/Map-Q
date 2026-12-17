package pt.uminho.mapq.comum;

import java.util.EnumSet;
import java.util.Set;

/**
 * Estados de um envio (glossário do M2) e transições válidas. Só o {UC1.4.c} Gestor do estado do envio muda o estado,
 * e só por estas transições (exceção justificada à propriedade 2 de Pipes and Filters, secção 8.4 do M2).
 */
public enum EstadoEnvio {
    EM_VALIDACAO("em validação"),
    REJEITADO("rejeitado"),
    PRONTO_A_PUBLICAR("pronto a publicar"),
    A_AGUARDAR_PUBLICACAO("a aguardar publicação"),
    /** UC2.6.2, fluxo 3a: a versão já está no portal, mas os metadados (selo, pontuação, NAP) ainda não. */
    A_AGUARDAR_METADADOS("a aguardar metadados"),
    PUBLICADO("publicado"),
    /**
     * O Portal MAP não respondeu dentro do prazo (PUBLICACAO_PRAZO_MS, contado desde a classificação): a F5 desiste
     * de publicar e o publicador é avisado para voltar a enviar. A validação e o selo ficam registados.
     */
    PUBLICACAO_CANCELADA("publicação cancelada");

    private final String descricao;

    EstadoEnvio(String descricao) {
        this.descricao = descricao;
    }

    public String descricao() {
        return descricao;
    }

    public Set<EstadoEnvio> seguintes() {
        return switch (this) {
            case EM_VALIDACAO -> EnumSet.of(REJEITADO, PRONTO_A_PUBLICAR);
            case PRONTO_A_PUBLICAR -> EnumSet.of(A_AGUARDAR_PUBLICACAO, A_AGUARDAR_METADADOS, PUBLICADO,
                    PUBLICACAO_CANCELADA);
            case A_AGUARDAR_PUBLICACAO -> EnumSet.of(A_AGUARDAR_METADADOS, PUBLICADO, PUBLICACAO_CANCELADA);
            case A_AGUARDAR_METADADOS -> EnumSet.of(PUBLICADO, PUBLICACAO_CANCELADA);
            case REJEITADO, PUBLICADO, PUBLICACAO_CANCELADA -> EnumSet.noneOf(EstadoEnvio.class);
        };
    }

    public boolean podeMudarPara(EstadoEnvio novo) {
        return seguintes().contains(novo);
    }
}
