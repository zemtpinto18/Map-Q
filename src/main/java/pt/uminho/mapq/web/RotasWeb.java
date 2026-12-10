package pt.uminho.mapq.web;

import java.util.Map;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;

import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.Json;

/**
 * Servidor web (artefacto map-q-web da vista física do M2): a interface do MAP-Q ({UC1.1.i} Ecrã de submissão
 * de dados, {UC6.1.i} Ecrã de relatórios de validação, {UC7.1.i} Painel de qualidade, {UC6.2.i} Caixa de
 * avisos). O balanceador de carga encaminha para aqui tudo o que não é a API de envio de ficheiros; os envios
 * feitos na página vão, pelo balanceador, para o nó de receção.
 */
public class RotasWeb extends RouteBuilder {

    private final BaseDados bd;

    public RotasWeb(BaseDados bd) {
        this.bd = bd;
    }

    @Override
    public void configure() {
        onException(Exception.class)
                .handled(true)
                .log("Pedido recusado: ${exception.message}")
                .process(e -> Json.responder(e, 503, Json.erro("Serviço temporariamente indisponível. Tente mais tarde.")));

        String pagina = recurso("/web/index.html");
        from("platform-http:/?httpMethodRestrict=GET").routeId("interface-web")
                .process(e -> {
                    e.getMessage().removeHeaders("*");
                    e.getMessage().setHeader(Exchange.CONTENT_TYPE, "text/html; charset=utf-8");
                    e.getMessage().setBody(pagina);
                });
        from("platform-http:/api/lista-envios?httpMethodRestrict=GET").routeId("listar-envios")
                .process(e -> Json.responder(e, 200, bd.listarEnvios(40)));
        from("platform-http:/api/catalogo?httpMethodRestrict=GET").routeId("listar-catalogo")
                .process(e -> Json.responder(e, 200, bd.listarCatalogo()));
        from("platform-http:/api/fontes?httpMethodRestrict=GET").routeId("listar-fontes")
                .process(e -> Json.responder(e, 200, bd.listarFontes()));
        from("platform-http:/api/avisos?httpMethodRestrict=GET").routeId("listar-avisos")
                .process(e -> Json.responder(e, 200, bd.listarAvisos(8)));
        // ficheiros de exemplo, para a demonstração com um clique
        // (pasta exemplos/, uma subpasta por formato: gtfs, geojson, csv e kml)
        from("platform-http:/exemplos/{formato}/{nome}?httpMethodRestrict=GET").routeId("ficheiros-exemplo")
                .process(e -> {
                    String formato = e.getIn().getHeader("formato", String.class);
                    String nome = e.getIn().getHeader("nome", String.class);
                    byte[] dados = formato != null && formato.matches("gtfs|geojson|csv|kml")
                            && nome != null && nome.matches("[a-z0-9-]+\\.(zip|geojson|csv|kml)")
                            ? recursoBytes("/exemplos/" + formato + "/" + nome) : null;
                    if (dados == null) {
                        Json.responder(e, 404, Json.erro("Exemplo não encontrado"));
                        return;
                    }
                    e.getMessage().removeHeaders("*");
                    e.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/octet-stream");
                    e.getMessage().setBody(dados);
                });
        // imagens da interface (ex.: o logótipo do cliente, Pentágono Urbano)
        from("platform-http:/imagens/{nome}?httpMethodRestrict=GET").routeId("imagens")
                .process(e -> {
                    String nome = e.getIn().getHeader("nome", String.class);
                    byte[] dados = nome != null && nome.matches("[a-z0-9-]+\\.(png|svg)")
                            ? recursoBytes("/web/imagens/" + nome) : null;
                    if (dados == null) {
                        Json.responder(e, 404, Json.erro("Imagem não encontrada"));
                        return;
                    }
                    e.getMessage().removeHeaders("*");
                    e.getMessage().setHeader(Exchange.CONTENT_TYPE, nome.endsWith(".svg") ? "image/svg+xml" : "image/png");
                    e.getMessage().setHeader("Cache-Control", "max-age=86400");
                    e.getMessage().setBody(dados);
                });
        // estado do Portal MAP simulado, pedido pelo servidor (a página não fala diretamente com o simulador)
        from("platform-http:/api/demo/portal?httpMethodRestrict=GET").routeId("demo-portal")
                .process(e -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>(Json.MAPPER.readValue(
                            pedirAoSimulador("GET", "/simulador/publicados"), Map.class));
                    m.put("publicadosMapq", bd.contarPublicados()); // a contagem do MAP-Q, não a do simulador
                    Json.responder(e, 200, m);
                });
        from("platform-http:/api/demo/portal/disponivel?httpMethodRestrict=POST").routeId("demo-portal-disponivel")
                .process(e -> {
                    String valor = String.valueOf(Boolean.parseBoolean(e.getIn().getHeader("valor", "true", String.class)));
                    Json.responder(e, 200, Json.MAPPER.readValue(
                            pedirAoSimulador("POST", "/simulador/disponivel?valor=" + valor), Map.class));
                });
        // só a atualização dos metadados em baixo (UC2.6.2, fluxo 3a: "a aguardar metadados")
        from("platform-http:/api/demo/portal/metadados?httpMethodRestrict=POST").routeId("demo-portal-metadados")
                .process(e -> {
                    String valor = String.valueOf(Boolean.parseBoolean(e.getIn().getHeader("valor", "true", String.class)));
                    Json.responder(e, 200, Json.MAPPER.readValue(
                            pedirAoSimulador("POST", "/simulador/metadados?valor=" + valor), Map.class));
                });

    }

    static String recurso(String caminho) {
        byte[] b = recursoBytes(caminho);
        return b == null ? "<h1>Interface não encontrada</h1>" : new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] recursoBytes(String caminho) {
        try (java.io.InputStream in = RotasWeb.class.getResourceAsStream(caminho)) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    private static final java.net.http.HttpClient HTTP = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(3)).build();

    private static String pedirAoSimulador(String metodo, String caminho) throws Exception {
        java.net.http.HttpRequest.Builder req = java.net.http.HttpRequest
                .newBuilder(java.net.URI.create(pt.uminho.mapq.comum.Config.ckanUrl() + caminho))
                .timeout(java.time.Duration.ofSeconds(5));
        req = "POST".equals(metodo) ? req.POST(java.net.http.HttpRequest.BodyPublishers.noBody()) : req.GET();
        return HTTP.send(req.build(), java.net.http.HttpResponse.BodyHandlers.ofString()).body();
    }

}
