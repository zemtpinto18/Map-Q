package pt.uminho.mapq.avaliacao.geojson;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;
import pt.uminho.mapq.avaliacao.VerificacoesComuns;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoGtfs.Coletor;

/**
 * Rota GeoJSON (DC3): as cinco verificações (UC2.1 a UC2.5) com as regras do RFC 7946. Ver a tabela de regras no
 * README (G01 a G12, A01 e A02).
 */
public final class ValidadorGeoJson {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> GEOMETRIAS = Set.of("Point", "MultiPoint", "LineString", "MultiLineString",
            "Polygon", "MultiPolygon", "GeometryCollection");

    private ValidadorGeoJson() {
    }

    public static List<Falha> validar(byte[] dados, RegrasQualidade regras, LocalDate hoje) {
        Coletor c = new Coletor(regras);
        JsonNode raiz;
        try {
            raiz = JSON.readTree(dados);
        } catch (Exception e) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "G01", "", "O ficheiro não é JSON válido"));
            return c.resultado();
        }
        // UC2.5: o GeoJSON publicado tem de ser uma coleção de elementos
        if (raiz == null || !"FeatureCollection".equals(raiz.path("type").asText())) {
            c.add(Falha.bloqueante(Dimensao.CONFORMIDADE, "G02", "", "O GeoJSON tem de ser uma FeatureCollection"));
            return c.resultado();
        }
        JsonNode features = raiz.path("features");
        // UC2.1
        if (!features.isArray() || features.isEmpty()) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "G03", "", "O GeoJSON não tem elementos (features)"));
            return c.resultado();
        }
        // UC2.5: o RFC 7946 retirou o membro "crs"; as coordenadas são sempre WGS84
        if (raiz.has("crs")) {
            c.add(Falha.aviso(Dimensao.CONFORMIDADE, "G12", "", 0,
                    "O membro \"crs\" já não faz parte do GeoJSON (RFC 7946): as coordenadas têm de estar em WGS84"));
        }
        LocalDate validade = VerificacoesComuns.data(VerificacoesComuns.texto(raiz, VerificacoesComuns.VALIDADE));
        Set<String> ids = new HashSet<>();
        Set<String> iguais = new HashSet<>();
        for (int i = 0; i < features.size(); i++) {
            JsonNode f = features.get(i);
            int n = i + 1;
            if (!"Feature".equals(f.path("type").asText())) {
                c.add(Falha.importante(Dimensao.CONFORMIDADE, "G11", "", n, "O elemento " + n + " não é do tipo Feature"));
            }
            JsonNode props = f.path("properties");
            JsonNode g = f.path("geometry");
            // UC2.1
            if (g.isMissingNode() || g.isNull() || !g.has("coordinates") && !g.has("geometries")) {
                c.add(Falha.importante(Dimensao.COMPLETUDE, "G04", "", n, "Elemento " + n + " sem geometria"));
            } else {
                String tipo = g.path("type").asText();
                if (!GEOMETRIAS.contains(tipo)) {
                    c.add(Falha.importante(Dimensao.CONFORMIDADE, "G10", "", n,
                            "O elemento " + n + " tem um tipo de geometria desconhecido: " + tipo));
                } else {
                    // UC2.2: todas as posições da geometria
                    List<double[]> pos = new ArrayList<>();
                    posicoes(g.path("coordinates"), pos);
                    VerificacoesComuns.verificarPosicoes(c, pos, "", n, "O elemento " + n, "G06", "G07");
                }
            }
            String nome = VerificacoesComuns.primeiroTexto(props, "nome", "name", "titulo", "title");
            // um id a null (ou vazio) não conta como identificador: dados reais de Braga têm "id": null em 83 de 103
            // elementos, que antes contavam todos como o identificador "null" repetido (G08)
            String id = temValor(f.get("id")) ? f.get("id").asText() : temValor(props.get("id")) ? props.get("id").asText() : null;
            if (nome == null && id == null) {
                c.add(Falha.aviso(Dimensao.COMPLETUDE, "G05", "", n, "O elemento " + n + " não tem identificador nem nome"));
            }
            // UC2.4: identificadores repetidos e elementos repetidos
            if (id != null && !ids.add(id)) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "G08", "", n, "O identificador " + id + " aparece repetido"));
            }
            if (!iguais.add(String.valueOf(props) + "|" + String.valueOf(g))) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "G09", "", n, "O elemento " + n + " é igual a um elemento anterior"));
            }
            if (validade == null) {
                validade = VerificacoesComuns.data(VerificacoesComuns.texto(props, VerificacoesComuns.VALIDADE));
            }
        }
        VerificacoesComuns.atualidade(c, validade, regras, hoje, "");
        return c.resultado();
    }

    private static void posicoes(JsonNode coords, List<double[]> out) {
        if (!coords.isArray()) {
            return;
        }
        if (coords.size() >= 2 && coords.get(0).isNumber() && coords.get(1).isNumber()) {
            out.add(new double[] {coords.get(0).asDouble(), coords.get(1).asDouble()});
            return;
        }
        if (coords.size() >= 1 && !coords.get(0).isArray()) {
            out.add(new double[] {Double.NaN, Double.NaN}); // posição mal formada
            return;
        }
        for (JsonNode c : coords) {
            posicoes(c, out);
        }
    }

    private static boolean temValor(JsonNode v) {
        return v != null && !v.isNull() && !v.asText().isBlank();
    }
}
