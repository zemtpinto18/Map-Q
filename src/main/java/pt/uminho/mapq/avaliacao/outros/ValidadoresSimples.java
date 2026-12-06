package pt.uminho.mapq.avaliacao.outros;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;

/**
 * Rotas de validação dos formatos GeoJSON, CSV e KML (DC3). No M3 têm só as verificações essenciais:
 * existem para mostrar que um formato novo é uma rota nova, sem mexer nas outras (propriedade 5).
 */
public final class ValidadoresSimples {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ValidadoresSimples() {
    }

    public static List<Falha> geoJson(byte[] dados) {
        List<Falha> f = new ArrayList<>();
        JsonNode raiz;
        try {
            raiz = JSON.readTree(dados);
        } catch (Exception e) {
            f.add(Falha.bloqueante(Dimensao.COMPLETUDE, "G01", "", "O ficheiro não é JSON válido"));
            return f;
        }
        if (!"FeatureCollection".equals(raiz.path("type").asText())) {
            f.add(Falha.bloqueante(Dimensao.CONFORMIDADE, "G02", "", "O GeoJSON tem de ser uma FeatureCollection"));
            return f;
        }
        JsonNode features = raiz.path("features");
        if (!features.isArray() || features.isEmpty()) {
            f.add(Falha.bloqueante(Dimensao.COMPLETUDE, "G03", "", "O GeoJSON não tem elementos (features)"));
            return f;
        }
        for (int i = 0; i < features.size(); i++) {
            JsonNode g = features.get(i).path("geometry");
            if (g.isMissingNode() || g.isNull() || !g.has("coordinates")) {
                f.add(Falha.importante(Dimensao.COMPLETUDE, "G04", "", i + 1, "Elemento " + (i + 1) + " sem geometria"));
            }
        }
        return f;
    }

    public static List<Falha> csv(byte[] dados) {
        List<Falha> f = new ArrayList<>();
        String texto = new String(dados, StandardCharsets.UTF_8).replace("﻿", "");
        String[] linhas = texto.split("\\r?\\n");
        if (linhas.length < 2) {
            f.add(Falha.bloqueante(Dimensao.COMPLETUDE, "S01", "", "O CSV não tem dados além do cabeçalho"));
            return f;
        }
        char sep = linhas[0].contains(";") && !linhas[0].contains(",") ? ';' : ',';
        int colunas = linhas[0].split(String.valueOf(sep), -1).length;
        for (int i = 1; i < linhas.length; i++) {
            if (linhas[i].isBlank()) {
                continue;
            }
            int n = linhas[i].split(String.valueOf(sep), -1).length;
            if (n != colunas) {
                f.add(Falha.importante(Dimensao.CONSISTENCIA, "S02", "", i + 1,
                        "A linha tem " + n + " colunas e o cabeçalho tem " + colunas));
            }
        }
        return f;
    }

    public static List<Falha> kml(byte[] dados) {
        List<Falha> f = new ArrayList<>();
        Document doc;
        try {
            DocumentBuilderFactory fab = DocumentBuilderFactory.newInstance();
            fab.setNamespaceAware(true);
            fab.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            doc = fab.newDocumentBuilder().parse(new ByteArrayInputStream(dados));
        } catch (Exception e) {
            f.add(Falha.bloqueante(Dimensao.COMPLETUDE, "M01", "", "O KML não é XML válido"));
            return f;
        }
        NodeList placemarks = doc.getElementsByTagNameNS("*", "Placemark");
        if (placemarks.getLength() == 0) {
            f.add(Falha.bloqueante(Dimensao.COMPLETUDE, "M02", "", "O KML não tem elementos (Placemark)"));
        }
        return f;
    }
}
