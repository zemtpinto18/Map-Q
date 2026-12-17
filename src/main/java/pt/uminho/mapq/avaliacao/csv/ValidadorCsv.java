package pt.uminho.mapq.avaliacao.csv;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;
import pt.uminho.mapq.avaliacao.VerificacoesComuns;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoGtfs.Coletor;

/**
 * Rota CSV (DC3): as cinco verificações (UC2.1 a UC2.5) com as regras do RFC 4180. Ver a tabela de regras no README
 * (S01 a S11, A01 e A02).
 */
public final class ValidadorCsv {


    private ValidadorCsv() {
    }

    public static List<Falha> validar(byte[] dados, RegrasQualidade regras, LocalDate hoje) {
        Coletor c = new Coletor(regras);
        String texto;
        try {
            // UC2.5: o texto tem de estar em UTF-8
            texto = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(dados)).toString();
        } catch (CharacterCodingException e) {
            c.add(Falha.importante(Dimensao.CONFORMIDADE, "S09", "", 0, "O ficheiro não está em UTF-8"));
            texto = new String(dados, StandardCharsets.ISO_8859_1);
        }
        texto = texto.replace("﻿", "");
        String[] linhas = texto.split("\\r?\\n");
        int ultima = linhas.length;
        while (ultima > 0 && linhas[ultima - 1].isBlank()) {
            ultima--;
        }
        // UC2.1
        if (ultima < 2) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "S01", "", "O CSV não tem dados além do cabeçalho"));
            return c.resultado();
        }
        char sep = linhas[0].contains(";") && !linhas[0].contains(",") ? ';' : ',';
        String[] cab = partir(linhas[0], sep);
        // UC2.5: cabeçalho com nomes de coluna únicos e não vazios
        Set<String> vistos = new HashSet<>();
        for (int j = 0; j < cab.length; j++) {
            String nome = cab[j].trim().toLowerCase(Locale.ROOT);
            cab[j] = nome;
            if (nome.isEmpty()) {
                c.add(Falha.importante(Dimensao.CONFORMIDADE, "S08", "", 1, "A coluna " + (j + 1) + " não tem nome"));
            } else if (!vistos.add(nome)) {
                c.add(Falha.importante(Dimensao.CONFORMIDADE, "S08", "", 1, "A coluna " + nome + " aparece repetida"));
            }
        }
        int colLat = VerificacoesComuns.indice(cab, "lat", "latitude", "stop_lat");
        int colLon = VerificacoesComuns.indice(cab, "lon", "lng", "longitude", "stop_lon");
        int colValidade = VerificacoesComuns.indice(cab, VerificacoesComuns.VALIDADE.toArray(new String[0]));
        // colunas numéricas: as que são numéricas na primeira linha de dados
        String[] primeira = partir(linhas[1], sep);
        boolean[] numerica = new boolean[cab.length];
        for (int j = 0; j < cab.length && j < primeira.length; j++) {
            numerica[j] = VerificacoesComuns.NUMERO.matcher(primeira[j].trim()).matches() && j != colLat && j != colLon;
        }
        // colunas que têm valor em pelo menos uma linha: uma coluna sempre vazia é um campo opcional que não se usa
        // (S11, Aviso), e não um valor em falta em cada linha (S03)
        boolean[] temValor = new boolean[cab.length];
        for (int i = 1; i < ultima; i++) {
            String[] v = partir(linhas[i], sep);
            for (int j = 0; j < v.length && j < cab.length; j++) {
                temValor[j] |= !v[j].isBlank();
            }
        }
        for (int j = 0; j < cab.length; j++) {
            if (!temValor[j] && !cab[j].isEmpty()) {
                c.add(Falha.aviso(Dimensao.COMPLETUDE, "S11", "", 1, "A coluna " + cab[j] + " não tem dados em nenhuma linha"));
            }
        }
        LocalDate validade = null;
        String anterior = null;
        for (int i = 1; i < ultima; i++) {
            if (linhas[i].isBlank()) {
                continue;
            }
            int n = i + 1;
            String[] v = partir(linhas[i], sep);
            // UC2.4: todas as linhas com a estrutura do cabeçalho; linhas repetidas
            if (v.length != cab.length) {
                c.add(Falha.importante(Dimensao.CONSISTENCIA, "S02", "", n,
                        "A linha tem " + v.length + " colunas e o cabeçalho tem " + cab.length));
            }
            if (linhas[i].equals(anterior)) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "S07", "", n, "A linha é igual à anterior"));
            }
            anterior = linhas[i];
            for (int j = 0; j < v.length && j < cab.length; j++) {
                String x = v[j].trim();
                // UC2.1: valores em falta
                if (x.isEmpty()) {
                    if (temValor[j]) {
                        c.add(Falha.importante(Dimensao.COMPLETUDE, "S03", "", n, "Falta o valor da coluna " + cab[j]));
                    }
                    continue;
                }
                // UC2.2: horas, números e coordenadas
                if (cab[j].startsWith("hora") || cab[j].endsWith("_time") || cab[j].equals("time")) {
                    if (!VerificacoesComuns.HORA.matcher(x).matches()) {
                        c.add(Falha.importante(Dimensao.VALORES, "S04", "", n, "Hora inválida na coluna " + cab[j] + ": " + x));
                    }
                } else if (numerica[j] && !VerificacoesComuns.NUMERO.matcher(x).matches()) {
                    c.add(Falha.importante(Dimensao.VALORES, "S06", "", n,
                            "A coluna " + cab[j] + " é numérica e tem o valor " + x));
                }
            }
            if (colLat >= 0 && colLon >= 0 && colLat < v.length && colLon < v.length
                    && !v[colLat].isBlank() && !v[colLon].isBlank()) {
                Double lat = VerificacoesComuns.numero(v[colLat]);
                Double lon = VerificacoesComuns.numero(v[colLon]);
                List<double[]> pos = new ArrayList<>();
                pos.add(new double[] {lon == null ? Double.NaN : lon, lat == null ? Double.NaN : lat});
                VerificacoesComuns.verificarPosicoes(c, pos, "", n, "A linha " + n, "S05", "S10");
            }
            if (colValidade >= 0 && colValidade < v.length) {
                validade = VerificacoesComuns.max(validade, VerificacoesComuns.data(v[colValidade].trim()));
            }
        }
        VerificacoesComuns.atualidade(c, validade, regras, hoje, "");
        return c.resultado();
    }

    /** Parte uma linha de CSV, respeitando campos entre aspas (RFC 4180). */
    static String[] partir(String linha, char sep) {
        List<String> campos = new ArrayList<>();
        StringBuilder atual = new StringBuilder();
        boolean aspas = false;
        for (int i = 0; i < linha.length(); i++) {
            char ch = linha.charAt(i);
            if (ch == '"') {
                if (aspas && i + 1 < linha.length() && linha.charAt(i + 1) == '"') {
                    atual.append('"');
                    i++;
                } else {
                    aspas = !aspas;
                }
            } else if (ch == sep && !aspas) {
                campos.add(atual.toString());
                atual.setLength(0);
            } else {
                atual.append(ch);
            }
        }
        campos.add(atual.toString());
        return campos.toArray(new String[0]);
    }
}
