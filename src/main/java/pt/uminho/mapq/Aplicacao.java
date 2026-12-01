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
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.Config;
import pt.uminho.mapq.publicacao.RotasPublicacao;
import pt.uminho.mapq.rececao.RotasRececao;

/**
 * Arranque do MAP-Q. O mesmo programa faz de qualquer nó da vista física do M2; a variável MAPQ_NO diz quais:
 * rececao, validacao, publicacao, alertas, ckan (simulador) ou todos. Assim, cada nó escala sozinho
 * (ex.: docker compose up --scale validacao=3), como pede a DC9.
 */
public final class Aplicacao {

    private Aplicacao() {
    }

    public static void main(String[] args) throws Exception {
        Set<String> nos = Arrays.stream(Config.nos().split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toSet());
        boolean todos = nos.contains("todos");

        BaseDados bd = BaseDados.daConfiguracao();
        ArmazenamentoObjetos arquivo = new ArmazenamentoObjetos(Config.arquivoDir());
        ClienteEstadoEnvio estado = new ClienteEstadoEnvio(Config.rececaoUrl());

        Main main = new Main();
        main.addInitialProperty("camel.main.name", "mapq-" + String.join("-", nos));
        main.addInitialProperty("kafka.brokers", Config.kafkaBrokers());
        main.addInitialProperty("ckan.url", Config.ckanUrl());
        boolean http = todos || nos.contains("rececao") || nos.contains("ckan");
        main.addInitialProperty("camel.server.enabled", String.valueOf(http));
        main.addInitialProperty("camel.server.port", String.valueOf(Config.httpPorta()));

        if (todos || nos.contains("rececao")) {
            main.configure().addRoutesBuilder(new RotasRececao(bd, arquivo));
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
