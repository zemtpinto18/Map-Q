package pt.uminho.mapq.comum;

import org.apache.camel.main.Main;

/**
 * Arranque comum aos nós da vista física do M2. Cada nó tem o seu jar e a sua classe principal
 * (rececao.jar, validacao.jar, publicacao.jar, alertas.jar, web.jar), e cada réplica de um nó arranca com a
 * mesma configuração (DC9).
 */
public final class Arranque {

    private Arranque() {
    }

    /** Prepara o Camel de um nó; http diz se o nó recebe pedidos HTTP. */
    public static Main preparar(String nome, boolean http) {
        Main main = new Main();
        main.addInitialProperty("camel.main.name", "mapq-" + nome);
        main.addInitialProperty("kafka.brokers", Config.kafkaBrokers());
        main.addInitialProperty("ckan.url", Config.ckanUrl());
        main.addInitialProperty("camel.server.enabled", String.valueOf(http));
        main.addInitialProperty("camel.server.port", String.valueOf(Config.httpPorta()));
        // o servidor HTTP do Camel tem um limite próprio para o corpo dos pedidos, mais baixo do que o do MAP-Q: um GTFS
        // real de 15 MB (CIM do Ave) era recusado com 413 antes de chegar à receção. Fica com o limite do MAP-Q
        // (MAX_TAMANHO_MB) e uma folga, para ser a receção a recusar os ficheiros grandes demais, com a mensagem dela.
        main.addInitialProperty("camel.server.maxBodySize", String.valueOf(Config.maxTamanhoBytes() + 1024 * 1024));
        return main;
    }
}
