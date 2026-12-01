package pt.uminho.mapq.rececao;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import pt.uminho.mapq.comum.Formato;

/**
 * {UC1.3.c} Identificador de formato e tipo. Decide o formato pelo conteúdo do ficheiro e, só em caso de
 * dúvida, pela extensão do nome. O resultado escolhe a rota de validação (DC3).
 */
public final class IdentificadorFormato {

    private IdentificadorFormato() {
    }

    public static Optional<Formato> identificar(byte[] dados, String nomeFicheiro) {
        if (dados == null || dados.length == 0) {
            return Optional.empty();
        }
        String nome = nomeFicheiro == null ? "" : nomeFicheiro.toLowerCase(Locale.ROOT);
        if (eZip(dados)) {
            return contemFicheiroGtfs(dados) || nome.endsWith(".zip") ? Optional.of(Formato.GTFS) : Optional.empty();
        }
        String inicio = new String(dados, 0, Math.min(dados.length, 2048), StandardCharsets.UTF_8)
                .replace("﻿", "").trim();
        String inicioMin = inicio.toLowerCase(Locale.ROOT);
        if (inicio.startsWith("{") && inicioMin.contains("\"type\"")) {
            return Optional.of(Formato.GEOJSON);
        }
        if (inicio.startsWith("<") && inicioMin.contains("<kml")) {
            return Optional.of(Formato.KML);
        }
        if (nome.endsWith(".geojson") || nome.endsWith(".json")) {
            return Optional.of(Formato.GEOJSON);
        }
        if (nome.endsWith(".kml")) {
            return Optional.of(Formato.KML);
        }
        if (nome.endsWith(".csv") || pareceCsv(inicio)) {
            return Optional.of(Formato.CSV);
        }
        return Optional.empty();
    }

    static boolean eZip(byte[] d) {
        return d.length >= 4 && d[0] == 'P' && d[1] == 'K' && d[2] == 3 && d[3] == 4;
    }

    private static boolean contemFicheiroGtfs(byte[] dados) {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(dados))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String n = e.getName().toLowerCase(Locale.ROOT);
                if (n.endsWith("stops.txt") || n.endsWith("routes.txt") || n.endsWith("agency.txt")) {
                    return true;
                }
            }
        } catch (IOException ex) {
            return false;
        }
        return false;
    }

    private static boolean pareceCsv(String inicio) {
        int fimLinha = inicio.indexOf('\n');
        String primeira = fimLinha < 0 ? inicio : inicio.substring(0, fimLinha);
        return primeira.contains(",") || primeira.contains(";");
    }
}
