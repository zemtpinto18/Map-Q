package pt.uminho.mapq.web;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pt.uminho.mapq.avaliacao.CatalogoRegras;
import pt.uminho.mapq.avaliacao.ClassificadorQualidade;
import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.Json;

/**
 * UC11.0 Configurar regras de qualidade, no servidor web: o {UC11.3.i} Ecrã de configuração das regras lê as
 * regras ativas e o histórico de versões, simula o efeito de valores novos nos datasets atuais (UC11.3, passo 3)
 * e guarda uma versão nova (UC11.2 e UC11.3, passo 4). Só o Gestor do Pentágono, com a sua chave, pode guardar
 * (RFT01, RFT02); a versão fica registada com o nome dele e o motivo (RFT03), e só vale para os envios seguintes
 * (RFT04): os envios já avaliados mantêm a versão com que foram avaliados. O ecrã lista também as regras de
 * validação, para o gestor ligar ou desligar cada uma (UC11.4).
 */
public class RotasRegras extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasRegras.class);

    private final BaseDados bd;
    private final ClassificadorQualidade classificador = new ClassificadorQualidade();

    public RotasRegras(BaseDados bd) {
        this.bd = bd;
    }

    @Override
    public void configure() {
        onException(Exception.class)
                .handled(true)
                .process(e -> {
                    // regista a causa verdadeira (por exemplo, o erro da base de dados), não só a mensagem do Camel
                    Throwable t = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
                    Throwable causa = t;
                    while (causa != null && causa.getCause() != null && causa.getCause() != causa) {
                        causa = causa.getCause();
                    }
                    LOG.warn("Pedido de regras recusado: {}", causa == null ? "?" : causa.toString(), t);
                    Json.responder(e, 503, Json.erro("Serviço temporariamente indisponível. Tente mais tarde."));
                });

        String pagina = RotasWeb.recurso("/web/regras.html");
        from("platform-http:/regras?httpMethodRestrict=GET").routeId("ecra-regras")
                .process(e -> {
                    e.getMessage().removeHeaders("*");
                    e.getMessage().setHeader(Exchange.CONTENT_TYPE, "text/html; charset=utf-8");
                    e.getMessage().setBody(pagina);
                });

        // regras ativas e histórico de versões
        from("platform-http:/api/regras?httpMethodRestrict=GET,POST").routeId("regras")
                .choice()
                    .when(header(Exchange.HTTP_METHOD).isEqualTo("GET")).process(this::ler)
                    .otherwise().process(this::guardar)
                .end();

        // UC11.3, passo 3: quanto mudaria a pontuação de cada dataset com os valores propostos
        from("platform-http:/api/regras/simular?httpMethodRestrict=POST").routeId("regras-simular")
                .process(this::simular);
    }

    private void ler(Exchange e) throws Exception {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("ativa", BaseDados.regrasParaMapa(bd.regrasAtivas()));
        r.put("versoes", bd.listarVersoesRegras());
        r.put("omissao", BaseDados.regrasParaMapa(RegrasQualidade.porOmissao()));
        // UC11.4: as regras de validação, com o número de datasets onde cada uma encontrou falhas no último envio
        Map<String, Integer> comFalha = bd.datasetsComFalhaPorRegra();
        List<Map<String, Object>> catalogo = new ArrayList<>();
        for (CatalogoRegras.Regra g : CatalogoRegras.todas()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codigo", g.codigo());
            m.put("descricao", g.descricao());
            m.put("dimensao", g.dimensao().name());
            m.put("gravidade", g.gravidade().name());
            m.put("formatos", g.formatos());
            m.put("obrigatoria", g.obrigatoria());
            m.put("datasets", comFalha.getOrDefault(g.codigo(), 0));
            catalogo.add(m);
        }
        r.put("catalogo", catalogo);
        Json.responder(e, 200, r);
    }

    private void guardar(Exchange e) throws Exception {
        Optional<String> gestor = bd.autenticarGestor(e.getIn().getHeader("X-Chave-Gestor", String.class));
        if (gestor.isEmpty()) {
            Json.responder(e, 401, Json.erro("Só o Gestor do Pentágono pode mudar as regras: chave de gestor inválida."));
            return;
        }
        Map<?, ?> pedido = Json.MAPPER.readValue(e.getIn().getBody(String.class), Map.class);
        RegrasQualidade novas = deMapa(pedido, "nova");
        List<String> problemas = novas.problemas();
        if (!problemas.isEmpty()) {
            Json.responder(e, 422, Map.of("erro", "As regras não são coerentes.", "problemas", problemas));
            return;
        }
        String descricao = String.valueOf(pedido.get("descricao") == null ? "" : pedido.get("descricao")).trim();
        if (descricao.isEmpty()) {
            Json.responder(e, 422, Map.of("erro", "Indique o motivo da mudança.",
                    "problemas", List.of("Escreva o motivo da mudança: fica registado com a versão (RFT03).")));
            return;
        }
        String versao = bd.criarVersaoRegras(novas, gestor.get(), descricao);
        LOG.info("Regras de qualidade: versão {} criada por {} ({})", versao, gestor.get(), descricao);
        Json.responder(e, 201, Map.of("versao", versao, "criadaPor", gestor.get()));
    }

    private void simular(Exchange e) throws Exception {
        Map<?, ?> pedido = Json.MAPPER.readValue(e.getIn().getBody(String.class), Map.class);
        RegrasQualidade novas = deMapa(pedido, "simulacao");
        List<String> problemas = novas.problemas();
        List<Map<String, Object>> linhas = new ArrayList<>();
        if (problemas.isEmpty()) {
            for (Map<String, Object> d : bd.ultimosEnviosClassificados()) {
                String envio = (String) d.get("envio");
                // UC11.4: sem as falhas das regras que ficariam desligadas (o selo pode melhorar)
                List<Falha> falhas = novas.soLigadas(bd.falhasDoEnvio(envio));
                Classificacao cl = classificador.classificar(falhas, novas,
                        bd.intervalosAteEnvio(envio, novas.intervalosRegularidade()));
                Map<String, Object> l = new LinkedHashMap<>(d);
                l.put("novaPontuacao", cl.pontuacao());
                l.put("media", cl.media());
                l.put("novoSelo", cl.selo().name());
                linhas.add(l);
            }
        }
        Json.responder(e, 200, Map.of("problemas", problemas, "datasets", linhas));
    }

    /** Lê as regras enviadas pela página (pesos em percentagem). */
    static RegrasQualidade deMapa(Map<?, ?> m, String versao) {
        RegrasQualidade base = RegrasQualidade.porOmissao();
        Map<Dimensao, Double> pesos = new EnumMap<>(Dimensao.class);
        Map<?, ?> p = m.get("pesos") instanceof Map<?, ?> x ? x : Map.of();
        for (Dimensao d : Dimensao.values()) {
            pesos.put(d, numero(p.get(d.name().toLowerCase()), base.pesos().get(d) * 100) / 100.0);
        }
        return new RegrasQualidade(versao,
                (int) numero(m.get("diasAvisoExpiracao"), base.diasAvisoExpiracao()),
                (int) numero(m.get("diasRegularidade"), base.diasRegularidade()),
                (int) numero(m.get("intervalosRegularidade"), base.intervalosRegularidade()),
                (int) numero(m.get("penalizacaoImportante"), base.penalizacaoImportante()),
                (int) numero(m.get("penalizacaoAviso"), base.penalizacaoAviso()),
                pesos,
                (int) numero(m.get("minimoBom"), base.minimoBom()),
                (int) numero(m.get("minimoAceitavel"), base.minimoAceitavel()),
                (int) numero(m.get("minimoFraco"), base.minimoFraco()),
                (int) numero(m.get("minimoDesatualizado"), base.minimoDesatualizado()),
                base.maxOcorrenciasPorRegra(), desligadas(m.get("regrasDesligadas")));
    }

    /** UC11.4: a lista de códigos das regras desligadas. */
    private static Set<String> desligadas(Object o) {
        Set<String> s = new TreeSet<>();
        if (o instanceof List<?> l) {
            for (Object x : l) {
                if (x != null && !x.toString().isBlank()) {
                    s.add(x.toString().trim().toUpperCase());
                }
            }
        }
        return s;
    }

    private static double numero(Object o, double omissao) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return o == null ? omissao : Double.parseDouble(o.toString().replace(',', '.'));
        } catch (NumberFormatException ex) {
            return omissao;
        }
    }
}
