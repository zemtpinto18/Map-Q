package pt.uminho.mapq.rececao;

import org.apache.camel.main.Main;

import pt.uminho.mapq.comum.ArmazenamentoObjetos;
import pt.uminho.mapq.comum.Arranque;
import pt.uminho.mapq.comum.BaseDados;

/** Nó de receção (rececao.jar): JVM + Apache Camel, atrás do balanceador de carga. */
public final class NoRececao {

    private NoRececao() {
    }

    public static void main(String[] args) throws Exception {
        Main main = Arranque.preparar("rececao", true);
        main.configure().addRoutesBuilder(new RotasRececao(BaseDados.daConfiguracao(),
                ArmazenamentoObjetos.daConfiguracao()));
        main.run(args);
    }
}
