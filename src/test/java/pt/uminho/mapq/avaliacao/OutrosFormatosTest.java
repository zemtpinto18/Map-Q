package pt.uminho.mapq.avaliacao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.csv.ValidadorCsv;
import pt.uminho.mapq.avaliacao.geojson.ValidadorGeoJson;
import pt.uminho.mapq.avaliacao.kml.ValidadorKml;

/** GeoJSON, CSV e KML passam pelas cinco verificações (UC2.1 a UC2.5), cada um com as regras do seu standard. */
class OutrosFormatosTest {

    private static final RegrasQualidade REGRAS = RegrasQualidade.porOmissao();
    private static final LocalDate HOJE = LocalDate.of(2026, 12, 6);

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static Set<String> regras(List<Falha> f) {
        return f.stream().map(Falha::regra).collect(Collectors.toSet());
    }

    private static Set<Dimensao> dimensoes(List<Falha> f) {
        return f.stream().map(Falha::dimensao).collect(Collectors.toSet());
    }

    @Test
    void geoJsonCorretoNaoTemFalhas() {
        String g = "{\"type\":\"FeatureCollection\",\"valido_ate\":\"2027-12-31\",\"features\":["
                + "{\"type\":\"Feature\",\"properties\":{\"nome\":\"Avenida Central\"},"
                + "\"geometry\":{\"type\":\"Point\",\"coordinates\":[-8.42,41.55]}}]}";
        assertEquals(List.of(), ValidadorGeoJson.validar(b(g), REGRAS, HOJE));
    }

    @Test
    void geoJsonCobreAsCincoDimensoes() {
        String g = "{\"type\":\"FeatureCollection\",\"crs\":{},\"valido_ate\":\"2026-11-30\",\"features\":["
                + "{\"type\":\"Feature\",\"id\":1,\"properties\":{\"nome\":\"A\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[-9.1,38.7]}},"
                + "{\"type\":\"Feature\",\"id\":1,\"properties\":{\"nome\":\"A\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[-9.1,38.7]}},"
                + "{\"type\":\"Feature\",\"properties\":{\"nome\":\"B\"},\"geometry\":null}]}";
        List<Falha> f = ValidadorGeoJson.validar(b(g), REGRAS, HOJE);
        assertTrue(regras(f).containsAll(Set.of("G04", "G07", "A01", "G08", "G12")), f.toString());
        assertEquals(Set.of(Dimensao.values()).size() - 1, dimensoes(f).size());   // todas menos a regularidade
    }

    @Test
    void geoJsonQueNaoEColecaoEBloqueante() {
        List<Falha> f = ValidadorGeoJson.validar(b("{\"type\":\"Point\",\"coordinates\":[1,2]}"), REGRAS, HOJE);
        assertEquals(Falha.Gravidade.BLOQUEANTE, f.get(0).gravidade());
    }

    @Test
    void csvCobreAsCincoDimensoes() {
        String c = "paragem;hora;ocupacao;lat;lon;valido_ate;paragem\n"
                + "AVC;08:00;34;41.55;-8.42;2026-12-10;x\n"
                + "AVC;08:00;34;41.55;-8.42;2026-12-10;x\n"
                + "SVI;25:99;muitos;38.7;-9.1;2026-12-10;x\n"
                + "HSP;;12;41.5;-8.4;2026-12-10;x\n";
        List<Falha> f = ValidadorCsv.validar(b(c), REGRAS, HOJE);
        assertTrue(regras(f).containsAll(Set.of("S03", "S04", "S06", "S10", "A02", "S07", "S08")), f.toString());
        assertEquals(5, dimensoes(f).size());
    }

    @Test
    void geojsonIdANullNaoContaComoIdentificadorRepetido() {
        // dados reais (suportes de bicicletas de Braga): "id": null em quase todos os elementos
        String g = "{\"type\":\"FeatureCollection\",\"features\":["
                + "{\"type\":\"Feature\",\"properties\":{\"id\":null},\"geometry\":{\"type\":\"Point\",\"coordinates\":[-8.42,41.55]}},"
                + "{\"type\":\"Feature\",\"properties\":{\"id\":null},\"geometry\":{\"type\":\"Point\",\"coordinates\":[-8.43,41.55]}}]}";
        List<Falha> f = ValidadorGeoJson.validar(b(g), REGRAS, HOJE);
        assertEquals(Set.of("G05"), regras(f));
    }

    @Test
    void csvColunaSempreVaziaEAvisoEValorEmFaltaEImportante() {
        // dados reais (contadores de Guimarães): campos opcionais sempre vazios não são valores em falta
        String c = "id,descricao,contagem\nA,,1\nB,,\nC,,3\n";
        List<Falha> f = ValidadorCsv.validar(b(c), REGRAS, HOJE);
        assertEquals(Set.of("S11", "S03"), regras(f));
        assertEquals(1L, f.stream().filter(x -> x.regra().equals("S03")).count()); // só a linha B, na contagem
        assertEquals(Falha.Gravidade.AVISO, f.stream().filter(x -> x.regra().equals("S11")).findFirst().get().gravidade());
    }

    @Test
    void csvComAspasNaoPartePelaVirgulaDentroDoCampo() {
        String c = "nome,ocupacao\n\"Avenida Central, Braga\",34\n";
        assertEquals(List.of(), ValidadorCsv.validar(b(c), REGRAS, HOJE));
    }

    @Test
    void kmlCorretoNaoTemFalhas() {
        String k = "<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><TimeSpan><end>2027-07-31</end></TimeSpan>"
                + "<Placemark><name>Terminal</name><Point><coordinates>-8.8278,41.6932</coordinates></Point></Placemark>"
                + "</Document></kml>";
        assertEquals(List.of(), ValidadorKml.validar(b(k), REGRAS, HOJE));
    }

    @Test
    void kmlCobreAsCincoDimensoes() {
        String k = "<kml xmlns=\"http://exemplo/outro\"><Document><TimeSpan><end>2026-01-31</end></TimeSpan>"
                + "<Placemark id=\"p\"><name>A</name><Point><coordinates>-9.1,38.7</coordinates></Point></Placemark>"
                + "<Placemark id=\"p\"><name>A</name><Point><coordinates>-9.1,38.7</coordinates></Point></Placemark>"
                + "<Placemark><name>B</name></Placemark></Document></kml>";
        List<Falha> f = ValidadorKml.validar(b(k), REGRAS, HOJE);
        assertTrue(regras(f).containsAll(Set.of("M03", "M06", "A01", "M07", "M09")), f.toString());
        assertEquals(5, dimensoes(f).size());
    }
}
