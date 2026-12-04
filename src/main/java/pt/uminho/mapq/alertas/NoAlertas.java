package pt.uminho.mapq.alertas;

import org.apache.camel.main.Main;

import pt.uminho.mapq.comum.Arranque;
import pt.uminho.mapq.comum.BaseDados;

/** Nó de alertas (alertas.jar): Gestor de alertas, Notificador e Serviço de email. */
public final class NoAlertas {

    private NoAlertas() {
    }

    public static void main(String[] args) throws Exception {
        Main main = Arranque.preparar("alertas", false);
        main.configure().addRoutesBuilder(new RotasAlertas(BaseDados.daConfiguracao()));
        main.run(args);
    }
}
