package pt.uminho.mapq;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

import pt.uminho.mapq.avaliacao.CatalogoRegras;
import pt.uminho.mapq.avaliacao.ClassificadorQualidade;
import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Selo;
import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.avaliacao.RegrasQualidade;
import pt.uminho.mapq.avaliacao.gtfs.FeedGtfs;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoAtualidade;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoCompletude;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoConformidade;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoConsistencia;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoGtfs;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoValores;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Formato;
import pt.uminho.mapq.rececao.IdentificadorFormato;

/** Testes do núcleo: correm sem Kafka nem base de dados. */
class NucleoTest {

    static final Clock HOJE = Clock.fixed(Instant.parse("2026-11-25T10:00:00Z"), ZoneOffset.UTC);
    static final RegrasQualidade REGRAS = RegrasQualidade.porOmissao();

    static Map<String, String> feedValido() {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("agency.txt", "agency_id,agency_name,agency_url,agency_timezone\nTUB,Transportes Urbanos de Braga,https://tub.pt,Europe/Lisbon\n");
        f.put("stops.txt", "stop_id,stop_name,stop_lat,stop_lon\nS1,Avenida Central,41.5503,-8.4200\nS2,Universidade do Minho,41.5610,-8.3970\n");
        f.put("routes.txt", "route_id,agency_id,route_short_name,route_long_name,route_type\n43,TUB,43,Centro - Gualtar,3\n");
        f.put("trips.txt", "route_id,service_id,trip_id\n43,UTEIS,T1\n");
        f.put("stop_times.txt", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nT1,08:00:00,08:00:00,S1,1\nT1,08:15:00,08:16:00,S2,2\n");
        f.put("calendar.txt", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nUTEIS,1,1,1,1,1,0,0,20260901,20270731\n");
        f.put("feed_info.txt", "feed_publisher_name,feed_publisher_url,feed_lang\nTUB,https://tub.pt,pt\n");
        return f;
    }

    static byte[] zip(Map<String, String> ficheiros) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (var e : ficheiros.entrySet()) {
                z.putNextEntry(new ZipEntry(e.getKey()));
                z.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }

    static List<Falha> validar(Map<String, String> ficheiros) throws Exception {
        FeedGtfs feed = FeedGtfs.ler(zip(ficheiros));
        List<Falha> falhas = new ArrayList<>(new VerificacaoCompletude().verificar(feed, REGRAS));
        if (falhas.stream().anyMatch(f -> f.gravidade() == Falha.Gravidade.BLOQUEANTE)) {
            return falhas;
        }
        List<VerificacaoGtfs> resto = List.of(new VerificacaoValores(), new VerificacaoAtualidade(HOJE),
                new VerificacaoConsistencia(), new VerificacaoConformidade());
        for (VerificacaoGtfs v : resto) {
            falhas.addAll(v.verificar(feed, REGRAS));
        }
        return falhas;
    }

    @Test
    void feedValidoTemSeloBom() throws Exception {
        List<Falha> falhas = validar(feedValido());
        Classificacao c = new ClassificadorQualidade().classificar(falhas, REGRAS, null);
        assertTrue(falhas.isEmpty(), () -> "falhas inesperadas: " + falhas);
        assertEquals(100, c.pontuacao());
        assertEquals(Selo.BOM, c.selo());                               // RN02
        assertTrue(c.indicacaoNap());                                   // RN06
    }

    @Test
    void semStopsEBloqueante() throws Exception {
        Map<String, String> f = feedValido();
        f.remove("stops.txt");
        Classificacao c = new ClassificadorQualidade().classificar(validar(f), REGRAS, null);
        assertTrue(c.bloqueante());
    }

    @Test
    void calendarioExpiradoDaDesatualizado() throws Exception {
        Map<String, String> f = feedValido();
        f.put("calendar.txt", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nUTEIS,1,1,1,1,1,0,0,20250901,20260731\n");
        List<Falha> falhas = validar(f);
        Classificacao c = new ClassificadorQualidade().classificar(falhas, REGRAS, null);
        assertFalse(c.bloqueante());
        assertEquals(Selo.DESATUALIZADO, c.selo());                     // RN01
        assertEquals(0, (int) c.porDimensao().get(Dimensao.ATUALIDADE));      // dados que já não estão em vigor
        assertFalse(c.indicacaoNap());                                  // RN06
        assertTrue(c.pontuacao() < 90);
    }

    @Test
    void referenciasPartidasDaoSeloFraco() throws Exception {
        Map<String, String> f = feedValido();
        f.put("stop_times.txt", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nT1,08:00:00,08:00:00,S1,1\nT9,25:99:00,08:16:00,S7,2\n");
        List<Falha> falhas = validar(f);
        assertTrue(falhas.stream().anyMatch(x -> x.regra().equals("K03")));
        assertTrue(falhas.stream().anyMatch(x -> x.regra().equals("K04")));
        assertTrue(falhas.stream().anyMatch(x -> x.regra().equals("V04")));
        Classificacao c = new ClassificadorQualidade().classificar(falhas, REGRAS, null);
        assertEquals(Selo.FRACO, c.selo());                             // RN04: há falhas Importantes
        assertFalse(c.indicacaoNap());                                  // RN06
        assertTrue(c.pontuacao() < 100);
    }

    @Test
    void soAvisosDaoSeloAceitavelEIndicacaoNap() throws Exception {
        Map<String, String> f = feedValido();
        f.remove("feed_info.txt");                                      // F03 é um Aviso
        List<Falha> falhas = validar(f);
        assertTrue(falhas.stream().allMatch(x -> x.gravidade() == Gravidade.AVISO), () -> "falhas: " + falhas);
        Classificacao c = new ClassificadorQualidade().classificar(falhas, REGRAS, null);
        assertEquals(Selo.ACEITAVEL, c.selo());                         // RN03
        assertTrue(c.indicacaoNap());                                   // RN06
    }

    @Test
    void paragemForaDoTerritorioEImportante() throws Exception {
        Map<String, String> f = feedValido();
        f.put("stops.txt", "stop_id,stop_name,stop_lat,stop_lon\nS1,Avenida Central,41.5503,-8.4200\nS2,Lisboa - Oriente,38.7678,-9.0990\n");
        List<Falha> falhas = validar(f);
        assertTrue(falhas.stream().anyMatch(x -> x.regra().equals("V02") && x.gravidade() == Gravidade.IMPORTANTE));
        assertEquals(Selo.FRACO, new ClassificadorQualidade().classificar(falhas, REGRAS, null).selo());
    }

    @Test
    void paragemNoPortoFicaDentroDaMargemESemViagensEAviso() throws Exception {
        // dados reais (CIM do Ave): as linhas intermunicipais vão ao Porto e a Vila Real
        Map<String, String> f = feedValido();
        f.put("stops.txt", f.get("stops.txt") + "S3,Porto - Trindade,41.1520,-8.6095\nS4,Vila Real,41.2960,-7.7460\n");
        List<Falha> falhas = validar(f);
        assertTrue(falhas.stream().noneMatch(x -> x.regra().equals("V02")), falhas::toString);
        assertEquals(1L, falhas.stream().filter(x -> x.regra().equals("K09") && x.gravidade() == Gravidade.AVISO).count());
    }

    @Test
    void velocidadeImpossivelEntreParagensEImportante() throws Exception {
        // dados reais (CIM do Ave): 39 km em 2 segundos
        Map<String, String> f = feedValido();
        f.put("stops.txt", "stop_id,stop_name,stop_lat,stop_lon\nS1,Avenida Central,41.5503,-8.4200\nS2,Póvoa de Lanhoso,41.5760,-8.2700\n");
        f.put("stop_times.txt", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nT1,08:00:00,08:00:00,S1,1\nT1,08:00:02,08:00:02,S2,2\n");
        List<Falha> falhas = validar(f);
        assertTrue(falhas.stream().anyMatch(x -> x.regra().equals("V07") && x.gravidade() == Gravidade.IMPORTANTE), falhas::toString);
        // com 15 minutos, os mesmos 12,7 km são normais
        f.put("stop_times.txt", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nT1,08:00:00,08:00:00,S1,1\nT1,08:15:00,08:15:00,S2,2\n");
        assertTrue(validar(f).stream().noneMatch(x -> x.regra().equals("V07")));
    }

    @Test
    void calendarioAExpirarEAviso() throws Exception {
        Map<String, String> f = feedValido();
        f.put("calendar.txt", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nUTEIS,1,1,1,1,1,0,0,20260901,20261128\n");
        List<Falha> falhas = validar(f);
        assertTrue(falhas.stream().anyMatch(x -> x.regra().equals(ClassificadorQualidade.REGRA_A_EXPIRAR)
                && x.gravidade() == Gravidade.AVISO));                  // RN10
        assertEquals(Selo.ACEITAVEL, new ClassificadorQualidade().classificar(falhas, REGRAS, null).selo());
    }

    @Test
    void registosDuplicadosSaoAviso() throws Exception {
        Map<String, String> f = feedValido();
        f.put("stop_times.txt", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nT1,08:00:00,08:00:00,S1,1\nT1,08:00:00,08:00:00,S1,1\nT1,08:15:00,08:16:00,S2,2\n");
        List<Falha> falhas = validar(f);
        assertTrue(falhas.stream().anyMatch(x -> x.regra().equals("K08") && x.gravidade() == Gravidade.AVISO));
        assertEquals(Selo.ACEITAVEL, new ClassificadorQualidade().classificar(falhas, REGRAS, null).selo());
    }

    @Test
    void regularidadeDeEnvio() {
        ClassificadorQualidade cq = new ClassificadorQualidade();
        // percentagem dos últimos 6 intervalos entre envios dentro dos 30 dias da RN08 (UC2.6.1, passo 3)
        assertEquals(100, regularidade(cq, null));                                   // primeiro envio
        assertEquals(100, regularidade(cq, List.of(10, 30, 5)));
        assertEquals(83, regularidade(cq, List.of(45, 10, 10, 10, 10, 10)));         // 5 de 6 a tempo
        assertEquals(50, regularidade(cq, List.of(45, 10)));
        assertEquals(100, regularidade(cq, List.of(1, 1, 1, 1, 1, 1, 90)));          // só os últimos 6 contam
        // a regularidade conta na pontuação (RN11) mas não é uma falha: o selo continua Bom (RN02)
        Classificacao c = cq.classificar(List.of(), REGRAS, List.of(90, 90, 90));
        assertEquals(Selo.BOM, c.selo());
        assertEquals(83, c.media());                                                 // 5 × 100 + 0, a dividir por 6
        assertEquals(98, c.pontuacao());                                             // 90 + 0,83 × 10
    }

    private static int regularidade(ClassificadorQualidade cq, List<Integer> intervalos) {
        return cq.classificar(List.of(), REGRAS, intervalos).porDimensao().get(Dimensao.REGULARIDADE);
    }

    @Test
    void pontuacaoFicaNaFaixaDoSelo() {
        ClassificadorQualidade cq = new ClassificadorQualidade();
        // só falta a licença: média 96, mas o selo é Fraco (RN04) e a pontuação fica na faixa 40–69
        Classificacao fraco = cq.classificar(List.of(Falha.importante(Dimensao.CONFORMIDADE, "F06", "", 0, "sem licença")),
                REGRAS, null);
        assertEquals(Selo.FRACO, fraco.selo());
        assertEquals(96, fraco.media());
        assertEquals(68, fraco.pontuacao());
        // muitos avisos: média baixa, mas um Aceitável fica sempre acima de qualquer Fraco
        List<Falha> avisos = new java.util.ArrayList<>();
        for (int i = 0; i < 30; i++) {
            avisos.add(Falha.aviso(Dimensao.CONSISTENCIA, "K" + i, "", 0, "aviso"));
            avisos.add(Falha.aviso(Dimensao.VALORES, "V" + i, "", 0, "aviso"));
        }
        Classificacao aceitavel = cq.classificar(avisos, REGRAS, null);
        assertEquals(Selo.ACEITAVEL, aceitavel.selo());
        assertTrue(aceitavel.pontuacao() >= 70 && aceitavel.pontuacao() > fraco.pontuacao());
        assertEquals(100, cq.classificar(List.of(), REGRAS, null).pontuacao());     // Bom sem nada a apontar
    }

    @Test
    void regrasIncoerentesSaoRecusadas() {
        RegrasQualidade r = RegrasQualidade.porOmissao();
        assertTrue(r.problemas().isEmpty());
        RegrasQualidade faixasTrocadas = new RegrasQualidade("x", 7, 30, 6, 25, 5, r.pesos(), 60, 70, 40, 20, 50);
        assertFalse(faixasTrocadas.problemas().isEmpty());                           // UC11.3, fluxo 3a
        RegrasQualidade avisoCaro = new RegrasQualidade("x", 7, 30, 6, 5, 25, r.pesos(), 90, 70, 40, 20, 50);
        assertFalse(avisoCaro.problemas().isEmpty());
    }

    @Test
    void regraDesligadaDeixaDeContar() {
        // UC11.4: com a S04 (hora inválida) desligada, um CSV com essa falha e um aviso passa de Fraco a Aceitável
        RegrasQualidade r = RegrasQualidade.porOmissao();
        RegrasQualidade semS04 = new RegrasQualidade("x", 7, 30, 6, 25, 5, r.pesos(), 90, 70, 40, 20, 50,
                java.util.Set.of("S04"));
        assertTrue(semS04.problemas().isEmpty());
        List<Falha> falhas = List.of(Falha.importante(Dimensao.VALORES, "S04", "", 3, "hora inválida"),
                Falha.aviso(Dimensao.CONSISTENCIA, "S07", "", 5, "linha repetida"));
        ClassificadorQualidade cq = new ClassificadorQualidade();
        assertEquals(Selo.FRACO, cq.classificar(falhas, r, null).selo());
        assertEquals(1, semS04.soLigadas(falhas).size());
        assertEquals(Selo.ACEITAVEL, cq.classificar(semS04.soLigadas(falhas), semS04, null).selo());
    }

    @Test
    void regrasObrigatoriasNaoSeDesligam() {
        // UC11.4, fluxo 2a: as Bloqueantes (standard do formato) e as das regras de negócio ficam sempre ligadas
        RegrasQualidade r = RegrasQualidade.porOmissao();
        for (String c : List.of("C02", "F06", "A01", "XYZ")) {
            RegrasQualidade d = new RegrasQualidade("x", 7, 30, 6, 25, 5, r.pesos(), 90, 70, 40, 20, 50, java.util.Set.of(c));
            assertFalse(d.problemas().isEmpty(), c);
            assertTrue(d.verifica(c), c);
        }
        assertTrue(CatalogoRegras.todas().stream().filter(g -> g.gravidade() == Gravidade.BLOQUEANTE)
                .noneMatch(CatalogoRegras.Regra::podeDesligar));
        assertTrue(CatalogoRegras.regra("F03").orElseThrow().podeDesligar());
    }

    @Test
    void identificaFormatos() throws Exception {
        assertEquals(Formato.GTFS, IdentificadorFormato.identificar(zip(feedValido()), "tub.zip").orElseThrow());
        assertEquals(Formato.GEOJSON, IdentificadorFormato.identificar(
                "{\"type\":\"FeatureCollection\",\"features\":[]}".getBytes(), "x").orElseThrow());
        assertEquals(Formato.CSV, IdentificadorFormato.identificar("a,b\n1,2\n".getBytes(), "x.csv").orElseThrow());
        assertTrue(IdentificadorFormato.identificar(new byte[] {1, 2, 3}, "x.bin").isEmpty());
    }

    @Test
    void transicoesDeEstado() {
        assertTrue(EstadoEnvio.EM_VALIDACAO.podeMudarPara(EstadoEnvio.PRONTO_A_PUBLICAR));
        assertTrue(EstadoEnvio.PRONTO_A_PUBLICAR.podeMudarPara(EstadoEnvio.A_AGUARDAR_PUBLICACAO));
        assertTrue(EstadoEnvio.A_AGUARDAR_PUBLICACAO.podeMudarPara(EstadoEnvio.PUBLICADO));
        assertFalse(EstadoEnvio.REJEITADO.podeMudarPara(EstadoEnvio.PUBLICADO));
        assertFalse(EstadoEnvio.EM_VALIDACAO.podeMudarPara(EstadoEnvio.PUBLICADO));
        // UC2.6.2, fluxo 3a
        assertTrue(EstadoEnvio.PRONTO_A_PUBLICAR.podeMudarPara(EstadoEnvio.A_AGUARDAR_METADADOS));
        assertTrue(EstadoEnvio.A_AGUARDAR_PUBLICACAO.podeMudarPara(EstadoEnvio.A_AGUARDAR_METADADOS));
        assertTrue(EstadoEnvio.A_AGUARDAR_METADADOS.podeMudarPara(EstadoEnvio.PUBLICADO));
        assertFalse(EstadoEnvio.A_AGUARDAR_METADADOS.podeMudarPara(EstadoEnvio.A_AGUARDAR_PUBLICACAO));
        // o prazo de publicação acabou: só um envio ainda por publicar pode ser cancelado, e não sai daí
        assertTrue(EstadoEnvio.A_AGUARDAR_PUBLICACAO.podeMudarPara(EstadoEnvio.PUBLICACAO_CANCELADA));
        assertTrue(EstadoEnvio.A_AGUARDAR_METADADOS.podeMudarPara(EstadoEnvio.PUBLICACAO_CANCELADA));
        assertFalse(EstadoEnvio.PUBLICADO.podeMudarPara(EstadoEnvio.PUBLICACAO_CANCELADA));
        assertTrue(EstadoEnvio.PUBLICACAO_CANCELADA.seguintes().isEmpty());
    }
}
