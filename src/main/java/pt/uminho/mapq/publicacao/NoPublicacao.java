package pt.uminho.mapq.publicacao;

import org.apache.camel.main.Main;

import pt.uminho.mapq.comum.Arranque;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.Config;

/** Nó de publicação (publicacao.jar): Gestor de publicação e Ligação ao Portal MAP (CKAN). */
public final class NoPublicacao {

    private NoPublicacao() {
    }

    public static void main(String[] args) throws Exception {
        Main main = Arranque.preparar("publicacao", false);
        main.configure().addRoutesBuilder(new RotasPublicacao(new ClienteEstadoEnvio(Config.rececaoUrl())));
        main.run(args);
    }
}
