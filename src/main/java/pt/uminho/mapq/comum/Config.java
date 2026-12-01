package pt.uminho.mapq.comum;

/** Configuração lida de variáveis de ambiente (cada réplica de um nó tem a mesma configuração, DC9). */
public final class Config {

    private Config() {
    }

    public static String env(String nome, String omissao) {
        String v = System.getenv(nome);
        return v == null || v.isBlank() ? omissao : v;
    }

    public static String kafkaBrokers() {
        return env("KAFKA_BROKERS", "localhost:9092");
    }

    public static String dbUrl() {
        return env("DB_URL", "jdbc:postgresql://localhost:5432/mapq");
    }

    public static String dbUtilizador() {
        return env("DB_USER", "mapq");
    }

    public static String dbPassword() {
        return env("DB_PASSWORD", "mapq");
    }

    public static String arquivoDir() {
        return env("ARQUIVO_DIR", "./dados/arquivo");
    }

    /** Endereço do nó de receção, onde está o Gestor do estado do envio. */
    public static String rececaoUrl() {
        return env("RECECAO_URL", "http://localhost:8080");
    }

    public static String ckanUrl() {
        return env("CKAN_URL", "http://localhost:8090");
    }

    public static int httpPorta() {
        return Integer.parseInt(env("HTTP_PORT", "8080"));
    }

    /** Nós a arrancar neste processo, separados por vírgulas (ex.: "validacao" ou "todos"). */
    public static String nos() {
        return env("MAPQ_NO", "todos");
    }
}
