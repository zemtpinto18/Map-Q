package pt.uminho.mapq;

import java.time.Clock;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.camel.main.Main;

import pt.uminho.mapq.alertas.RotasAlertas;
import pt.uminho.mapq.avaliacao.RotasClassificacao;
import pt.uminho.mapq.avaliacao.RotasValidacao;
import pt.uminho.mapq.ckan.RotasCkanSimulado;
import pt.uminho.mapq.comum.ArmazenamentoObjetos;
import pt.uminho.mapq.comum.Arranque;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.Config;
import pt.uminho.mapq.publicacao.RotasPublicacao;
import pt.uminho.mapq.rececao.RotasRececao;
import pt.uminho.mapq.web.RotasRegras;
import pt.uminho.mapq.web.RotasWeb;

/**
 * Arranque de vários nós num só processo (mapq.jar), para desenvolvimento sem Docker. A variável MAPQ_NO diz
 * quais: rececao, web, validacao, publicacao, alertas, ckan (simulador) ou todos. No docker-compose cada nó da
 * vista física do M2 corre o seu próprio jar (rececao.jar, validacao.jar, ...), com as suas réplicas (DC9).
 */
public final class Aplicacao {

    private Aplicacao() {
    }

    public static void main(String[] args) throws Exception {
        Set<String> nos = Arrays.stream(Config.nos().split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        boolean todos = nos.contains("todos");

        BaseDados bd = BaseDados.daConfiguracao();
        ArmazenamentoObjetos arquivo = ArmazenamentoObjetos.daConfiguracao();
        ClienteEstadoEnvio estado = new ClienteEstadoEnvio(Config.rececaoUrl());

        boolean http = todos || nos.contains("rececao") || nos.contains("web") || nos.contains("ckan");
        Main main = Arranque.preparar(String.join("-", nos), http);

        if (todos || nos.contains("rececao")) {
            main.configure().addRoutesBuilder(new RotasRececao(bd, arquivo));
        }
        if (todos || nos.contains("web")) {
            main.configure().addRoutesBuilder(new RotasWeb(bd));
            main.configure().addRoutesBuilder(new RotasRegras(bd)); // UC11.0 Configurar regras de qualidade
        }
        if (todos || nos.contains("validacao")) {
            main.configure().addRoutesBuilder(new RotasValidacao(bd, arquivo, Clock.systemDefaultZone()));
            main.configure().addRoutesBuilder(new RotasClassificacao(bd, estado));
        }
        if (todos || nos.contains("publicacao")) {
            main.configure().addRoutesBuilder(new RotasPublicacao(estado));
        }
        if (todos || nos.contains("alertas")) {
            main.configure().addRoutesBuilder(new RotasAlertas(bd));
        }
        if (todos || nos.contains("ckan")) {
            main.configure().addRoutesBuilder(new RotasCkanSimulado());
        }
        main.run(args);
    }
}
