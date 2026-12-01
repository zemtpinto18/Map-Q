package pt.uminho.mapq.avaliacao.gtfs;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Um feed GTFS lido de um ZIP: cada ficheiro .txt é uma tabela com cabeçalho e linhas.
 * É só leitura: as verificações consultam o feed e não o alteram.
 */
public final class FeedGtfs {

    /** Uma tabela GTFS. A linha 2 do ficheiro é a primeira linha de dados (a 1 é o cabeçalho). */
    public record Tabela(String nome, List<String> colunas, List<Map<String, String>> linhas) {

        public boolean temColuna(String coluna) {
            return colunas.contains(coluna);
        }

        /** Número da linha no ficheiro original para o índice da lista de linhas. */
        public static int linhaNoFicheiro(int indice) {
            return indice + 2;
        }
    }

    private final Map<String, Tabela> tabelas;

    private FeedGtfs(Map<String, Tabela> tabelas) {
        this.tabelas = tabelas;
    }

    /** @throws IOException se o ficheiro não for um ZIP legível */
    public static FeedGtfs ler(byte[] zip) throws IOException {
        Map<String, Tabela> tabelas = new LinkedHashMap<>();
        boolean algumaEntrada = false;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                algumaEntrada = true;
                if (e.isDirectory()) {
                    continue;
                }
                String nome = e.getName();
                int barra = nome.lastIndexOf('/');
                if (barra >= 0) {
                    nome = nome.substring(barra + 1);
                }
                nome = nome.toLowerCase(Locale.ROOT);
                if (!nome.endsWith(".txt")) {
                    continue;
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                in.transferTo(buf);
                tabelas.put(nome, lerCsv(nome, buf.toString(StandardCharsets.UTF_8)));
            }
        }
        if (!algumaEntrada) {
            throw new IOException("O ficheiro não é um ZIP válido ou está vazio");
        }
        return new FeedGtfs(tabelas);
    }

    public boolean tem(String ficheiro) {
        return tabelas.containsKey(ficheiro);
    }

    public Tabela tabela(String ficheiro) {
        return tabelas.get(ficheiro);
    }

    public List<Map<String, String>> linhas(String ficheiro) {
        Tabela t = tabelas.get(ficheiro);
        return t == null ? Collections.emptyList() : t.linhas();
    }

    static Tabela lerCsv(String nome, String texto) {
        if (texto.startsWith("﻿")) {
            texto = texto.substring(1);
        }
        List<List<String>> registos = parseCsv(texto);
        if (registos.isEmpty()) {
            return new Tabela(nome, List.of(), List.of());
        }
        List<String> colunas = new ArrayList<>();
        for (String c : registos.get(0)) {
            colunas.add(c.trim());
        }
        List<Map<String, String>> linhas = new ArrayList<>();
        for (int i = 1; i < registos.size(); i++) {
            List<String> r = registos.get(i);
            if (r.size() == 1 && r.get(0).isBlank()) {
                continue;
            }
            Map<String, String> linha = new HashMap<>();
            for (int j = 0; j < colunas.size(); j++) {
                linha.put(colunas.get(j), j < r.size() ? r.get(j).trim() : "");
            }
            linhas.add(linha);
        }
        return new Tabela(nome, List.copyOf(colunas), linhas);
    }

    /** CSV segundo a RFC 4180 (aspas, aspas duplicadas, quebras de linha dentro de aspas). */
    static List<List<String>> parseCsv(String texto) {
        List<List<String>> registos = new ArrayList<>();
        List<String> atual = new ArrayList<>();
        StringBuilder campo = new StringBuilder();
        boolean aspas = false;
        for (int i = 0; i < texto.length(); i++) {
            char c = texto.charAt(i);
            if (aspas) {
                if (c == '"') {
                    if (i + 1 < texto.length() && texto.charAt(i + 1) == '"') {
                        campo.append('"');
                        i++;
                    } else {
                        aspas = false;
                    }
                } else {
                    campo.append(c);
                }
            } else if (c == '"') {
                aspas = true;
            } else if (c == ',') {
                atual.add(campo.toString());
                campo.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < texto.length() && texto.charAt(i + 1) == '\n') {
                    i++;
                }
                atual.add(campo.toString());
                campo.setLength(0);
                registos.add(atual);
                atual = new ArrayList<>();
            } else {
                campo.append(c);
            }
        }
        if (campo.length() > 0 || !atual.isEmpty()) {
            atual.add(campo.toString());
            registos.add(atual);
        }
        return registos;
    }
}
