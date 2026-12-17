package pt.uminho.mapq.rotas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.camel.Exchange;
import org.junit.jupiter.api.Test;

import pt.uminho.mapq.alertas.RotasAlertas;
import pt.uminho.mapq.avaliacao.RotasClassificacao;
import pt.uminho.mapq.avaliacao.RotasValidacao;
import pt.uminho.mapq.comum.ArmazenamentoPasta;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Formato;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.AlertaAberto;
import pt.uminho.mapq.comum.Mensagens.EnvioRegistado;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
import pt.uminho.mapq.comum.Mensagens.RegraEmFalha;
import pt.uminho.mapq.comum.Mensagens.ResolucaoDeAlertas;
import pt.uminho.mapq.comum.Mensagens.ValidacaoConcluida;
import pt.uminho.mapq.publicacao.RotasPublicacao;
import pt.uminho.mapq.rececao.RotasRececao;

/**
 * Um teste por filter, com mensagens válidas e inválidas (guião do M3, secção 7). Cada rota corre num contexto Camel
 * próprio, com a entrada e os tópicos Kafka simulados (Bancada) e sem base de dados (Falsos). Verifica-se o que o
 * filter escreve em cada tópico de saída, e que uma mensagem que não se lê vai para o tópico rejeitados.
 */
class RotasFiltrosTest {

    static final String ILEGIVEL = "isto não é JSON";

    static ValidacaoConcluida validacao(boolean bloqueante, List<RegraEmFalha> regras) {
        EnvioRegistado e = EnvioRegistado.de("e1", "cm-braga", "braga-rede-tp", Formato.GTFS, "e1/f.zip", "f.zip",
                List.of(30, 29));
        return ValidacaoConcluida.de(e, "2026.3", regras.size(), bloqueante, regras);
    }

    // ---------------------------------------------------------------- F1 Receber ficheiro

    @Test
    void f1AceitaUmFicheiroEEscreveNoTopicoEnvios() throws Exception {
        Falsos.Bd bd = new Falsos.Bd();
        Path pasta = Files.createTempDirectory("mapq-f1");
        try (Bancada b = new Bancada(new RotasRececao(bd, new ArmazenamentoPasta(pasta.toString())),
                "F1-receber-ficheiro", "envios",
                List.of("F1-entregar-no-topico-envios", "ficheiro-do-envio", "consultar-envio", "gestor-estado-envio"),
                null)) {
            Exchange r = b.enviar(Files.readAllBytes(Path.of("exemplos/gtfs/bom-tudo-certo.zip")), Map.of(
                    "X-Fonte", "cm-braga", "X-Chave", "demo-cm-braga", "X-Dataset", "braga-rede-tp",
                    "X-Nome-Ficheiro", "bom.zip"));
            assertEquals(202, r.getMessage().getHeader(Exchange.HTTP_RESPONSE_CODE, Integer.class));
            assertEquals(1, b.para("envios").size());
            Map<String, Object> m = b.para("envios").get(0).corpo();
            assertEquals("envioRegistado", m.get("tipo"));
            assertEquals(2, m.get("versao"));
            assertEquals(List.of(28, 31), m.get("intervalos"));
        }
    }

    @Test
    void f1RecusaUmaFonteDesconhecidaSemEscreverNoTopico() throws Exception {
        Falsos.Bd bd = new Falsos.Bd();
        try (Bancada b = new Bancada(new RotasRececao(bd, new ArmazenamentoPasta(
                Files.createTempDirectory("mapq-f1").toString())), "F1-receber-ficheiro", "envios",
                List.of("F1-entregar-no-topico-envios", "ficheiro-do-envio", "consultar-envio", "gestor-estado-envio"),
                null)) {
            Exchange r = b.enviar("qualquer coisa".getBytes(), Map.of("X-Fonte", "intrusa", "X-Chave", "x"));
            assertEquals(401, r.getMessage().getHeader(Exchange.HTTP_RESPONSE_CODE, Integer.class));
            assertTrue(b.saidas.isEmpty());
            assertTrue(bd.pedidos.contains("recusada 401"));
        }
    }

    // ---------------------------------------------------------------- F3 Validar

    private static final ArmazenamentoPasta ARQUIVO = arquivo();

    private static ArmazenamentoPasta arquivo() {
        try {
            return new ArmazenamentoPasta(Files.createTempDirectory("mapq-f3").toString());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Bancada f3(Falsos.Bd bd) throws Exception {
        return new Bancada(new RotasValidacao(bd, ARQUIVO, Clock.systemDefaultZone()), "F3-validar", null, List.of(),
                null);
    }

    /** Um envio de um ficheiro de exemplo, guardado no armazenamento como a F1 o guardaria. */
    private static String envio(String ficheiro) throws Exception {
        String ref = ARQUIVO.guardar("e1", Path.of(ficheiro).getFileName().toString(),
                Files.readAllBytes(Path.of("exemplos", ficheiro)));
        return Json.texto(EnvioRegistado.de("e1", "cm-braga", "braga-rede-tp", Formato.GTFS, ref,
                Path.of(ficheiro).getFileName().toString(), List.of(30)));
    }

    @Test
    void f3ValidaUmGtfsCorretoEEntregaEmValidados() throws Exception {
        try (Bancada b = f3(new Falsos.Bd())) {
            b.enviar(envio("gtfs/bom-tudo-certo.zip"));
            assertEquals(1, b.para("validados").size());
            Map<String, Object> m = b.para("validados").get(0).corpo();
            assertEquals("validacaoConcluida", m.get("tipo"));
            assertEquals(false, m.get("bloqueante"));
            assertEquals(List.of(), m.get("regrasEmFalha"));
        }
    }

    @Test
    void f3MarcaComoBloqueanteUmGtfsSemParagens() throws Exception {
        try (Bancada b = f3(new Falsos.Bd())) {
            b.enviar(envio("gtfs/rejeitado-sem-paragens.zip"));
            Map<String, Object> m = b.para("validados").get(0).corpo();
            assertEquals(true, m.get("bloqueante"));
        }
    }

    @Test
    void f3PoeUmaMensagemIlegivelNosRejeitados() throws Exception {
        try (Bancada b = f3(new Falsos.Bd())) {
            b.enviar(ILEGIVEL);
            assertEquals(1, b.para("rejeitados").size());
            assertEquals("F3 Validar", b.para("rejeitados").get(0).corpo().get("filter"));
            assertTrue(b.para("validados").isEmpty());
        }
    }

    // ---------------------------------------------------------------- F4 Classificar

    private static Bancada f4(Falsos.Bd bd, Falsos.Estado estado) throws Exception {
        return new Bancada(new RotasClassificacao(bd, estado), "F4-classificar", null, List.of(), null);
    }

    @Test
    void f4SemFalhasPublicaComSeloBomEResolveAlertas() throws Exception {
        Falsos.Estado estado = new Falsos.Estado();
        try (Bancada b = f4(new Falsos.Bd(), estado)) {
            b.enviar(Json.texto(validacao(false, List.of())));
            assertEquals("BOM", b.para("prontos-a-publicar").get(0).corpo().get("selo").toString().toUpperCase());
            assertEquals("resolucaoDeAlertas", b.para("falhas").get(0).tipo());
            assertEquals(List.of(EstadoEnvio.PRONTO_A_PUBLICAR), estado.mudancas);
        }
    }

    @Test
    void f4ComFalhaImportantePublicaComSeloFracoEAvisa() throws Exception {
        try (Bancada b = f4(new Falsos.Bd(), new Falsos.Estado())) {
            b.enviar(Json.texto(validacao(false, List.of(
                    new RegraEmFalha("F06", "CONFORMIDADE", "IMPORTANTE", 1, "Dataset sem licença")))));
            assertEquals(1, b.para("prontos-a-publicar").size());
            assertTrue(b.para("falhas").stream().anyMatch(s -> "SELO_FRACO".equals(s.corpo().get("problema"))));
        }
    }

    @Test
    void f4ComFalhaBloqueanteRejeitaENaoPublica() throws Exception {
        Falsos.Estado estado = new Falsos.Estado();
        try (Bancada b = f4(new Falsos.Bd(), estado)) {
            b.enviar(Json.texto(validacao(true, List.of(
                    new RegraEmFalha("C02", "COMPLETUDE", "BLOQUEANTE", 1, "Falta o stops.txt")))));
            assertTrue(b.para("prontos-a-publicar").isEmpty());
            assertEquals("ENVIO_REJEITADO", b.para("falhas").get(0).corpo().get("problema"));
            assertEquals(List.of(EstadoEnvio.REJEITADO), estado.mudancas);
        }
    }

    @Test
    void f4PoeUmaMensagemIlegivelNosRejeitados() throws Exception {
        try (Bancada b = f4(new Falsos.Bd(), new Falsos.Estado())) {
            b.enviar(ILEGIVEL);
            assertEquals("F4 Classificar", b.para("rejeitados").get(0).corpo().get("filter"));
            assertTrue(b.para("prontos-a-publicar").isEmpty());
        }
    }

    // ---------------------------------------------------------------- F5 Publicar

    private static Bancada f5(Falsos.Estado estado) throws Exception {
        return new Bancada(new RotasPublicacao(estado), "F5-publicar", "rejeitados", List.of(), a -> {
            // o Portal MAP (CKAN) simulado: responde sempre com sucesso
            a.weaveByToUri(".*resource_create").replace().setBody(a.constant("{\"success\":true}"));
            a.weaveByToUri(".*package_patch").replace().setBody(a.constant("{\"success\":true}"));
        });
    }

    @Test
    void f5PublicaAVersaoEOsMetadadosEMarcaComoPublicado() throws Exception {
        Falsos.Estado estado = new Falsos.Estado();
        try (Bancada b = f5(estado)) {
            ValidacaoConcluida v = validacao(false, List.of());
            b.enviar(Json.texto(ProntoAPublicar.de(v, 100, "Bom", true)));
            assertEquals(List.of(EstadoEnvio.PUBLICADO), estado.mudancas);
            // publicado: pede à F6 que resolva o alerta de uma publicação cancelada antes, se houver
            assertEquals(1, b.saidas.size());
            assertEquals("resolucaoDeAlertas", b.para("falhas").get(0).tipo());
            assertEquals(List.of("PUBLICACAO_CANCELADA"), b.para("falhas").get(0).corpo().get("tipos"));
        }
    }

    /** Um pronto a publicar classificado há tanto tempo que o prazo de publicação (1 hora) já passou. */
    private static ProntoAPublicar classificadoHaDuasHoras() {
        ProntoAPublicar p = ProntoAPublicar.de(validacao(false, List.of()), 68, "Fraco", false);
        return new ProntoAPublicar(p.tipo(), p.versao(), p.id(), p.fonte(), p.dataset(), p.formato(), p.referencia(),
                p.pontuacao(), p.selo(), p.indicacaoNap(), Instant.now().minus(Duration.ofHours(2)).toString(),
                p.recebidoEm());
    }

    @Test
    void f5CancelaAPublicacaoQuandoOPortalNaoRespondeDentroDoPrazo() throws Exception {
        Falsos.Estado estado = new Falsos.Estado();
        try (Bancada b = new Bancada(new RotasPublicacao(estado), "F5-publicar", "rejeitados", List.of(), a -> {
            // o Portal MAP em baixo
            a.weaveByToUri(".*resource_create").replace().throwException(new IOException("Connection refused"));
            a.weaveByToUri(".*package_patch").replace().throwException(new IOException("Connection refused"));
        })) {
            b.enviar(Json.texto(classificadoHaDuasHoras()));
            assertEquals(List.of(EstadoEnvio.PUBLICACAO_CANCELADA), estado.mudancas);
            // a mensagem original fica nos rejeitados, com o motivo, e a F6 recebe a falha para avisar o publicador
            assertTrue(((String) b.para("rejeitados").get(0).corpo().get("motivo")).startsWith("publicação cancelada"));
            Bancada.Saida falha = b.para("falhas").get(0);
            assertEquals("falhaDeQualidade", falha.tipo());
            assertEquals("PUBLICACAO_CANCELADA", falha.corpo().get("problema"));
            assertEquals(2, b.saidas.size());
        }
    }

    @Test
    void f5VoltaATentarDentroDoPrazoEPublicaQuandoOPortalVolta() throws Exception {
        Falsos.Estado estado = new Falsos.Estado();
        AtomicInteger pedidos = new AtomicInteger();
        try (Bancada b = new Bancada(new RotasPublicacao(estado), "F5-publicar", "rejeitados", List.of(), a -> {
            // o Portal MAP falha o primeiro pedido e responde ao segundo
            a.weaveByToUri(".*resource_create").replace().process(e -> {
                if (pedidos.incrementAndGet() == 1) {
                    throw new IOException("Connection refused");
                }
                e.getIn().setBody("{\"success\":true}");
            });
            a.weaveByToUri(".*package_patch").replace().setBody(a.constant("{\"success\":true}"));
        })) {
            b.enviar(Json.texto(ProntoAPublicar.de(validacao(false, List.of()), 100, "Bom", true)));
            assertEquals(2, pedidos.get());
            assertEquals(List.of(EstadoEnvio.A_AGUARDAR_PUBLICACAO, EstadoEnvio.PUBLICADO), estado.mudancas);
            assertTrue(b.para("rejeitados").isEmpty());
        }
    }

    @Test
    void f5PoeUmaMensagemIlegivelNosRejeitados() throws Exception {
        Falsos.Estado estado = new Falsos.Estado();
        try (Bancada b = f5(estado)) {
            b.enviar(ILEGIVEL);
            assertEquals("F5 Publicar", b.para("rejeitados").get(0).corpo().get("filter"));
            assertTrue(estado.mudancas.isEmpty());
        }
    }

    // ---------------------------------------------------------------- F6 Gerar alerta e F7 Notificar

    @Test
    void f6AbreUmAlertaEEscreveNoTopicoAvisos() throws Exception {
        Falsos.Bd bd = new Falsos.Bd();
        try (Bancada b = new Bancada(new RotasAlertas(bd), "F6-gerar-alerta", null, List.of("F7-notificar"), null)) {
            b.enviar(Json.texto(FalhaDeQualidade.seloComAviso(validacao(false, List.of()), "Fraco", false, 68)));
            assertEquals("alertaAberto", b.para("avisos").get(0).tipo());
            assertTrue(bd.pedidos.contains("registarAlerta SELO_FRACO"));
        }
    }

    @Test
    void f6ResolveAlertasSemEscreverEmAvisos() throws Exception {
        Falsos.Bd bd = new Falsos.Bd();
        try (Bancada b = new Bancada(new RotasAlertas(bd), "F6-gerar-alerta", null, List.of("F7-notificar"), null)) {
            b.enviar(Json.texto(ResolucaoDeAlertas.de(validacao(false, List.of()), List.of("SELO_FRACO"))));
            assertTrue(b.saidas.isEmpty());
            assertTrue(bd.pedidos.contains("resolverAlertas [SELO_FRACO]"));
        }
    }

    @Test
    void f6PoeUmaMensagemIlegivelNosRejeitados() throws Exception {
        try (Bancada b = new Bancada(new RotasAlertas(new Falsos.Bd()), "F6-gerar-alerta", null,
                List.of("F7-notificar"), null)) {
            b.enviar(ILEGIVEL);
            assertEquals("F6 Gerar alerta", b.para("rejeitados").get(0).corpo().get("filter"));
        }
    }

    @Test
    void f7AvisaOPublicadorUmaSoVez() throws Exception {
        Falsos.Bd bd = new Falsos.Bd();
        try (Bancada b = new Bancada(new RotasAlertas(bd), "F7-notificar", "rejeitados", List.of("F6-gerar-alerta"),
                null)) {
            String alerta = Json.texto(AlertaAberto.de(7, FalhaDeQualidade.seloComAviso(validacao(false, List.of()),
                    "Fraco", false, 68)));
            b.enviar(alerta);
            b.enviar(alerta); // a mesma mensagem repetida
            assertEquals(2, bd.pedidos.stream().filter(p -> p.equals("registarAvisos 7")).count());
            assertTrue(bd.avisado);
            assertTrue(b.saidas.isEmpty());
        }
    }

    @Test
    void f7PoeUmaMensagemIlegivelNosRejeitados() throws Exception {
        try (Bancada b = new Bancada(new RotasAlertas(new Falsos.Bd()), "F7-notificar", "rejeitados",
                List.of("F6-gerar-alerta"), null)) {
            b.enviar(ILEGIVEL);
            assertEquals("F7 Notificar", b.para("rejeitados").get(0).corpo().get("filter"));
        }
    }
}
