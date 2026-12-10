package pt.uminho.mapq.web;

import org.apache.camel.main.Main;

import pt.uminho.mapq.comum.Arranque;
import pt.uminho.mapq.comum.BaseDados;

/** Servidor web (web.jar, artefacto map-q-web do M2): a interface do MAP-Q, atrás do balanceador de carga. */
public final class NoWeb {

    private NoWeb() {
    }

    public static void main(String[] args) throws Exception {
        Main main = Arranque.preparar("web", true);
        BaseDados bd = BaseDados.daConfiguracao();
        main.configure().addRoutesBuilder(new RotasWeb(bd));
        main.configure().addRoutesBuilder(new RotasRegras(bd)); // UC11.0 Configurar regras de qualidade
        main.run(args);
    }
}
