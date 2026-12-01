package pt.uminho.mapq.comum;

import java.util.EnumSet;
import java.util.Set;

/**
 * Estados de um envio e transições válidas. Só o {UC1.4.c} Gestor do estado do envio muda o estado,
 * e só por estas transições (exceção justificada à propriedade 2 de Pipes and Filters, secção 8.4 do M2).
 */
public enum EstadoEnvio {
    EM_VALIDACAO("em validação"),
    REJEITADO("rejeitado"),
    PRONTO_A_PUBLICAR("pronto a publicar"),
    A_AGUARDAR_PUBLICACAO("a aguardar publicação"),
    PUBLICADO("publicado");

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
            case PRONTO_A_PUBLICAR -> EnumSet.of(A_AGUARDAR_PUBLICACAO, PUBLICADO);
            case A_AGUARDAR_PUBLICACAO -> EnumSet.of(PUBLICADO);
            case REJEITADO, PUBLICADO -> EnumSet.noneOf(EstadoEnvio.class);
        };
    }

    public boolean podeMudarPara(EstadoEnvio novo) {
        return seguintes().contains(novo);
    }

    public boolean finalizado() {
        return seguintes().isEmpty();
    }
}
