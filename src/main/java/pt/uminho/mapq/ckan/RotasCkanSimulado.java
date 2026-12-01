package pt.uminho.mapq.ckan;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.camel.builder.RouteBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.type.TypeReference;

import pt.uminho.mapq.comum.Json;

/**
 * Simulador do Portal MAP (CKAN), só para testes e demonstração: responde como a ação package_patch da API do
 * CKAN e pode ser posto "em baixo" para mostrar o cenário de falha S3.
 *
 * POST /simulador/disponivel?valor=false  → o portal passa a responder 503
 * POST /simulador/disponivel?valor=true   → volta ao normal
 * GET  /simulador/publicados              → o que foi publicado
 */
public class RotasCkanSimulado extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasCkanSimulado.class);

    private final AtomicBoolean disponivel = new AtomicBoolean(true);
    private final List<Map<String, Object>> publicados = new CopyOnWriteArrayList<>();

    @Override
    public void configure() {
        from("platform-http:/api/3/action/package_patch?httpMethodRestrict=POST").routeId("ckan-simulado")
                .process(e -> {
                    if (!disponivel.get()) {
                        LOG.warn("CKAN simulado em baixo: pedido recusado com 503");
                        Json.responder(e, 503, Map.of("success", false, "error", "Serviço indisponível (simulado)"));
                        return;
                    }
                    Map<String, Object> pedido = Json.MAPPER.readValue(e.getIn().getBody(String.class),
                            new TypeReference<Map<String, Object>>() { });
                    Map<String, Object> registo = new LinkedHashMap<>(pedido);
                    registo.put("publicado_em", Instant.now().toString());
                    publicados.add(registo);
                    LOG.info("CKAN simulado: dataset {} atualizado", pedido.get("id"));
                    Json.responder(e, 200, Map.of("success", true, "result", registo));
                });

        from("platform-http:/simulador/disponivel?httpMethodRestrict=POST").routeId("ckan-simulado-disponivel")
                .process(e -> {
                    boolean valor = Boolean.parseBoolean(e.getIn().getHeader("valor", "true", String.class));
                    disponivel.set(valor);
                    LOG.warn("CKAN simulado: disponível = {}", valor);
                    Json.responder(e, 200, Map.of("disponivel", valor));
                });

        from("platform-http:/simulador/publicados?httpMethodRestrict=GET").routeId("ckan-simulado-publicados")
                .process(e -> Json.responder(e, 200, Map.of("disponivel", disponivel.get(), "publicados", publicados)));
    }
}
