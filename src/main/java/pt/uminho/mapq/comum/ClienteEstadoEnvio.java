package pt.uminho.mapq.comum;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Pedido síncrono ao {UC1.4.c} Gestor do estado do envio, que corre no nó de receção (M2, secção 6.4.3:
 * "validação e publicação → receção"). Usado pelo Classificador e pelo Gestor de publicação.
 */
public final class ClienteEstadoEnvio {

    public static final class TransicaoInvalida extends RuntimeException {
        public TransicaoInvalida(String msg) {
            super(msg);
        }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String base;

    public ClienteEstadoEnvio(String base) {
        this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    public void mudar(String id, EstadoEnvio novo, String motivo) throws IOException, InterruptedException {
        String url = base + "/interno/envios/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/estado?para="
                + novo.name() + "&motivo=" + URLEncoder.encode(motivo == null ? "" : motivo, StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 409 || resp.statusCode() == 404) {
            throw new TransicaoInvalida("Mudança recusada para " + novo + ": " + resp.body());
        }
        if (resp.statusCode() / 100 != 2) {
            throw new IOException("Gestor do estado do envio respondeu " + resp.statusCode());
        }
    }
}
