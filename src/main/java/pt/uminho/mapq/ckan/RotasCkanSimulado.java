package pt.uminho.mapq.ckan;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.camel.builder.RouteBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.type.TypeReference;

import pt.uminho.mapq.comum.Json;

/**
 * Simulador do Portal MAP (CKAN), só para testes e demonstração. Responde como as duas ações da API do CKAN que
 * o MAP-Q usa (resource_create para a nova versão e package_patch para os metadados) e pode ser posto "em baixo"
 * para mostrar o cenário de falha S3 e o fluxo 3a do UC2.6.2.
 *
 * POST /simulador/disponivel?valor=false  → o portal inteiro passa a responder 503
 * POST /simulador/metadados?valor=false   → só a atualização dos metadados responde 503 (UC2.6.2, fluxo 3a)
 * POST /simulador/disponivel?valor=true   → volta ao normal (o mesmo para metadados)
 * GET  /simulador/publicados              → os datasets, com as versões e os metadados recebidos
 */
public class RotasCkanSimulado extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasCkanSimulado.class);

    private final AtomicBoolean disponivel = new AtomicBoolean(true);
    private final AtomicBoolean metadadosDisponiveis = new AtomicBoolean(true);
    /** dataset → ficha com as versões (resources) e os metadados (extras). */
    private final Map<String, Map<String, Object>> datasets = new ConcurrentHashMap<>();
    /** Registo cronológico do que foi feito, para a demonstração. */
    private final List<Map<String, Object>> publicados = new CopyOnWriteArrayList<>();

    @Override
    public void configure() {
        from("platform-http:/api/3/action/resource_create?httpMethodRestrict=POST").routeId("ckan-resource-create")
                .process(e -> {
                    if (!disponivel.get()) {
                        indisponivel(e, "resource_create");
                        return;
                    }
                    Map<String, Object> pedido = ler(e);
                    String dataset = String.valueOf(pedido.get("package_id"));
                    Map<String, Object> ficha = ficha(dataset);
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> versoes = (List<Map<String, Object>>) ficha.get("resources");
                    // idempotente: a mesma versão (o mesmo envio) não é acrescentada duas vezes
                    boolean nova = versoes.stream().noneMatch(v -> v.get("name").equals(pedido.get("name")));
                    if (nova) {
                        Map<String, Object> v = new LinkedHashMap<>(pedido);
                        v.put("criada_em", Instant.now().toString());
                        versoes.add(v);
                        registar("nova versão", dataset, pedido);
                    }
                    LOG.info("CKAN simulado: {} do dataset {}", nova ? "nova versão" : "versão já existente", dataset);
                    Json.responder(e, 200, Map.of("success", true, "result", pedido));
                });

        from("platform-http:/api/3/action/package_patch?httpMethodRestrict=POST").routeId("ckan-package-patch")
                .process(e -> {
                    if (!disponivel.get() || !metadadosDisponiveis.get()) {
                        indisponivel(e, "package_patch");
                        return;
                    }
                    Map<String, Object> pedido = ler(e);
                    String dataset = String.valueOf(pedido.get("id"));
                    Map<String, Object> ficha = ficha(dataset);
                    Object extras = pedido.get("extras");
                    ficha.put("extras", extras == null ? List.of() : extras);
                    ficha.put("metadados_atualizados_em", Instant.now().toString());
                    registar("metadados", dataset, pedido);
                    LOG.info("CKAN simulado: metadados do dataset {} atualizados", dataset);
                    Json.responder(e, 200, Map.of("success", true, "result", ficha));
                });

        from("platform-http:/simulador/disponivel?httpMethodRestrict=POST").routeId("ckan-simulado-disponivel")
                .process(e -> {
                    boolean valor = Boolean.parseBoolean(e.getIn().getHeader("valor", "true", String.class));
                    disponivel.set(valor);
                    if (valor) {
                        metadadosDisponiveis.set(true);
                    }
                    LOG.warn("CKAN simulado: disponível = {}", valor);
                    Json.responder(e, 200, estado());
                });

        from("platform-http:/simulador/metadados?httpMethodRestrict=POST").routeId("ckan-simulado-metadados")
                .process(e -> {
                    boolean valor = Boolean.parseBoolean(e.getIn().getHeader("valor", "true", String.class));
                    metadadosDisponiveis.set(valor);
                    LOG.warn("CKAN simulado: atualização de metadados disponível = {}", valor);
                    Json.responder(e, 200, estado());
                });

        from("platform-http:/simulador/publicados?httpMethodRestrict=GET").routeId("ckan-simulado-publicados")
                .process(e -> {
                    Map<String, Object> r = new LinkedHashMap<>(estado());
                    r.put("publicados", publicados);
                    r.put("datasets", datasets);
                    Json.responder(e, 200, r);
                });
    }

    private Map<String, Object> estado() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("disponivel", disponivel.get());
        m.put("metadadosDisponiveis", metadadosDisponiveis.get());
        return m;
    }

    private static void indisponivel(org.apache.camel.Exchange e, String acao) {
        LOG.warn("CKAN simulado em baixo: {} recusado com 503", acao);
        Json.responder(e, 503, Map.of("success", false, "error", "Serviço indisponível (simulado)"));
    }

    private static Map<String, Object> ler(org.apache.camel.Exchange e) throws Exception {
        return Json.MAPPER.readValue(e.getIn().getBody(String.class), new TypeReference<Map<String, Object>>() { });
    }

    private Map<String, Object> ficha(String dataset) {
        return datasets.computeIfAbsent(dataset, d -> {
            Map<String, Object> f = new ConcurrentHashMap<>();
            f.put("id", d);
            f.put("resources", new CopyOnWriteArrayList<Map<String, Object>>());
            f.put("extras", List.of());
            return f;
        });
    }

    private void registar(String acao, String dataset, Map<String, Object> pedido) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("acao", acao);
        r.put("dataset", dataset);
        r.put("pedido", pedido);
        r.put("em", Instant.now().toString());
        publicados.add(r);
    }
}
