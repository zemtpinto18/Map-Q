package pt.uminho.mapq.avaliacao;

import java.time.Clock;

import org.apache.camel.main.Main;

import pt.uminho.mapq.comum.ArmazenamentoObjetos;
import pt.uminho.mapq.comum.Arranque;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.Config;

/** Nó de validação (validacao.jar): JVM + Apache Camel, com o Motor de validação e o Classificador. */
public final class NoValidacao {

    private NoValidacao() {
    }

    public static void main(String[] args) throws Exception {
        BaseDados bd = BaseDados.daConfiguracao();
        Main main = Arranque.preparar("validacao", false);
        main.configure().addRoutesBuilder(new RotasValidacao(bd, ArmazenamentoObjetos.daConfiguracao(),
                Clock.systemDefaultZone()));
        main.configure().addRoutesBuilder(new RotasClassificacao(bd, new ClienteEstadoEnvio(Config.rececaoUrl())));
        main.run(args);
    }
}
