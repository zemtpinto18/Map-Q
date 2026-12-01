package pt.uminho.mapq.rececao;

import java.sql.SQLException;
import java.util.Optional;

import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.EstadoEnvio;

/**
 * {UC1.4.c} Gestor do estado do envio. É o único que muda o estado de um envio, e só por transições válidas.
 * Os nós de validação e de publicação pedem-lhe as mudanças por HTTPS (pedido síncrono, M2 secção 6.4.3).
 */
public final class GestorEstadoEnvio {

    public enum Resultado { MUDADO, JA_ESTAVA, INVALIDO, NAO_EXISTE }

    private final BaseDados bd;

    public GestorEstadoEnvio(BaseDados bd) {
        this.bd = bd;
    }

    public Resultado mudar(String id, EstadoEnvio novo, String motivo) throws SQLException {
        for (int tentativa = 0; tentativa < 3; tentativa++) {
            Optional<EstadoEnvio> atual = bd.estadoDoEnvio(id);
            if (atual.isEmpty()) {
                return Resultado.NAO_EXISTE;
            }
            if (atual.get() == novo) {
                return Resultado.JA_ESTAVA; // pedido repetido (ex.: mensagem reprocessada): idempotente
            }
            if (!atual.get().podeMudarPara(novo)) {
                return Resultado.INVALIDO;
            }
            if (bd.mudarEstado(id, atual.get(), novo, motivo)) {
                return Resultado.MUDADO;
            }
            // outra réplica mudou o estado entretanto: volta a ler e tenta de novo
        }
        return Resultado.INVALIDO;
    }
}
