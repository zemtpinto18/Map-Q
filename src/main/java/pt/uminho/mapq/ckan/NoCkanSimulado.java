package pt.uminho.mapq.ckan;

import org.apache.camel.main.Main;

import pt.uminho.mapq.comum.Arranque;

/** Simulador do Portal MAP (CKAN), sistema externo ao MAP-Q, para a demonstração (ckan-simulado.jar). */
public final class NoCkanSimulado {

    private NoCkanSimulado() {
    }

    public static void main(String[] args) throws Exception {
        Main main = Arranque.preparar("ckan-simulado", true);
        main.configure().addRoutesBuilder(new RotasCkanSimulado());
        main.run(args);
    }
}
