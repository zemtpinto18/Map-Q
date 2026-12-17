package pt.uminho.mapq.avaliacao.gtfs;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Um feed GTFS lido de um ZIP: cada ficheiro .txt é uma tabela com cabeçalho e linhas.
 * É só leitura: as verificações consultam o feed e não o alteram.
 *
 * Pensado para ficheiros grandes (RNF07: GTFS de 50 MB). Cada ficheiro é lido aos poucos, sem o carregar
 * inteiro como texto; cada linha fica guardada como um vetor de valores, e os valores repetidos (ids de
 * paragens e viagens, horas) são guardados uma só vez. Um ZIP que, descomprimido, passe do limite é recusado
 * com {@link DemasiadoGrande}, em vez de esgotar a memória do nó de validação.
 */
public final class FeedGtfs {

    /** Limite do conteúdo descomprimido de um feed (protege o nó de validação de "bombas ZIP"). */
    public static final long MAX_DESCOMPRIMIDO = 2_000_000_000L;
    /** A partir daqui deixa de se partilhar valores repetidos, para o próprio índice não crescer sem fim. */
    private static final int MAX_VALORES_PARTILHADOS = 2_000_000;

    /** O feed passa do tamanho que o nó de validação consegue tratar. */
    public static final class DemasiadoGrande extends IOException {
        public DemasiadoGrande(String msg) {
            super(msg);
        }
    }

    /** Uma tabela GTFS. A linha 2 do ficheiro é a primeira linha de dados (a 1 é o cabeçalho). */
    public static final class Tabela {
        private final String nome;
        private final List<String> colunas;
        private final Map<String, Integer> indice;
        private final List<String[]> registos;
        private final List<Map<String, String>> linhas;

        Tabela(String nome, List<String> colunas, List<String[]> registos) {
            this.nome = nome;
            this.colunas = List.copyOf(colunas);
            this.indice = new HashMap<>();
            for (int i = 0; i < this.colunas.size(); i++) {
                indice.putIfAbsent(this.colunas.get(i), i);
            }
            this.registos = registos;
            this.linhas = new AbstractList<>() {
                @Override
                public Map<String, String> get(int i) {
                    return new Linha(registos.get(i));
                }

                @Override
                public int size() {
                    return registos.size();
                }
            };
        }

        public String nome() {
            return nome;
        }

        public List<String> colunas() {
            return colunas;
        }

        /** As linhas de dados, cada uma vista como coluna → valor (os valores vêm sem espaços à volta). */
        public List<Map<String, String>> linhas() {
            return linhas;
        }

        public boolean temColuna(String coluna) {
            return indice.containsKey(coluna);
        }

        /** Número da linha no ficheiro original para o índice da lista de linhas. */
        public static int linhaNoFicheiro(int indice) {
            return indice + 2;
        }

        /** Vista de uma linha como mapa, sem copiar os valores. Colunas a mais na linha são ignoradas. */
        private final class Linha extends AbstractMap<String, String> {
            private final String[] valores;

            Linha(String[] valores) {
                this.valores = valores;
            }

            @Override
            public String get(Object coluna) {
                Integer i = indice.get(coluna);
                if (i == null) {
                    return null;
                }
                return i < valores.length ? valores[i] : "";
            }

            @Override
            public boolean containsKey(Object coluna) {
                return indice.containsKey(coluna);
            }

            @Override
            public Set<Map.Entry<String, String>> entrySet() {
                Set<Map.Entry<String, String>> s = new LinkedHashSet<>();
                for (Map.Entry<String, Integer> e : indice.entrySet()) {
                    s.add(new SimpleImmutableEntry<>(e.getKey(), get(e.getKey())));
                }
                return s;
            }
        }
    }

    private final Map<String, Tabela> tabelas;

    private FeedGtfs(Map<String, Tabela> tabelas) {
        this.tabelas = tabelas;
    }

    /** Os ficheiros que as regras de validação leem; os outros não se guardam em memória. */
    static final Set<String> USADOS = Set.of("agency.txt", "stops.txt", "routes.txt", "trips.txt", "stop_times.txt",
            "calendar.txt", "calendar_dates.txt", "feed_info.txt");

    /**
     * @throws DemasiadoGrande se o conteúdo descomprimido passar de {@link #MAX_DESCOMPRIMIDO}
     * @throws IOException     se o ficheiro não for um ZIP legível
     */
    public static FeedGtfs ler(byte[] zip) throws IOException {
        return ler(zip, MAX_DESCOMPRIMIDO);
    }

    static FeedGtfs ler(byte[] zip, long maxDescomprimido) throws IOException {
        Map<String, Tabela> tabelas = new LinkedHashMap<>();
        boolean algumaEntrada = false;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            Contador contador = new Contador(in, maxDescomprimido);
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
                if (!USADOS.contains(nome)) {
                    // ficheiros que as regras não usam (shapes.txt, tarifas, ficheiros próprios do operador): só se
                    // descomprimem para contar o tamanho (limite contra ZIPs que rebentam). No GTFS real da CIM do Ave,
                    // o shapes.txt tem 49 dos 67 MB e mais de um milhão de linhas.
                    contador.transferTo(OutputStream.nullOutputStream());
                    continue;
                }
                // o leitor não é fechado aqui: fechá-lo fecharia o ZIP inteiro
                Reader leitor = new BufferedReader(new InputStreamReader(contador, StandardCharsets.UTF_8), 1 << 16);
                tabelas.put(nome, lerCsv(nome, leitor));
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

    /** Lê uma tabela CSV a partir do texto (usado pelos testes). */
    static Tabela lerCsv(String nome, String texto) throws IOException {
        return lerCsv(nome, new java.io.StringReader(texto));
    }

    /**
     * Lê um CSV segundo a RFC 4180 (aspas, aspas duplicadas, quebras de linha dentro de aspas), registo a
     * registo, sem carregar o ficheiro inteiro.
     */
    static Tabela lerCsv(String nome, Reader in) throws IOException {
        Map<String, String> partilhados = new HashMap<>();
        List<String> colunas = null;
        List<String[]> registos = new ArrayList<>();
        List<String> atual = new ArrayList<>();
        StringBuilder campo = new StringBuilder();
        boolean aspas = false;
        boolean inicio = true;
        int c;
        while ((c = in.read()) != -1) {
            if (inicio) {
                inicio = false;
                if (c == '﻿') {
                    continue; // marca BOM no início do ficheiro
                }
            }
            if (aspas) {
                if (c == '"') {
                    in.mark(1);
                    int seguinte = in.read();
                    if (seguinte == '"') {
                        campo.append('"');
                    } else {
                        aspas = false;
                        if (seguinte != -1) {
                            in.reset();
                        }
                    }
                } else {
                    campo.append((char) c);
                }
            } else if (c == '"') {
                aspas = true;
            } else if (c == ',') {
                atual.add(campo.toString());
                campo.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r') {
                    in.mark(1);
                    int seguinte = in.read();
                    if (seguinte != '\n' && seguinte != -1) {
                        in.reset();
                    }
                }
                atual.add(campo.toString());
                campo.setLength(0);
                colunas = guardar(atual, colunas, registos, partilhados);
                atual = new ArrayList<>();
            } else {
                campo.append((char) c);
            }
        }
        if (campo.length() > 0 || !atual.isEmpty()) {
            atual.add(campo.toString());
            colunas = guardar(atual, colunas, registos, partilhados);
        }
        return new Tabela(nome, colunas == null ? List.of() : colunas, registos);
    }

    /** Guarda um registo: o primeiro é o cabeçalho; as linhas vazias são ignoradas. Devolve as colunas. */
    private static List<String> guardar(List<String> registo, List<String> colunas, List<String[]> registos,
                                        Map<String, String> partilhados) {
        if (colunas == null) {
            List<String> cab = new ArrayList<>();
            for (String s : registo) {
                cab.add(s.trim());
            }
            return cab;
        }
        if (registo.size() == 1 && registo.get(0).isBlank()) {
            return colunas;
        }
        int n = Math.min(registo.size(), colunas.size());
        String[] valores = new String[n];
        for (int j = 0; j < n; j++) {
            String v = registo.get(j).trim();
            String ja = partilhados.get(v);
            if (ja != null) {
                v = ja;
            } else if (partilhados.size() < MAX_VALORES_PARTILHADOS) {
                partilhados.put(v, v);
            }
            valores[j] = v;
        }
        registos.add(valores);
        return colunas;
    }

    /** Conta os bytes descomprimidos lidos do ZIP e para quando passam do limite. */
    private static final class Contador extends FilterInputStream {
        private final long max;
        private long lidos;

        Contador(InputStream in, long max) {
            super(in);
            this.max = max;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                somar(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                somar(n);
            }
            return n;
        }

        @Override
        public void close() {
            // o ZIP é fechado por quem o abriu
        }

        private void somar(long n) throws DemasiadoGrande {
            lidos += n;
            if (lidos > max) {
                throw new DemasiadoGrande("O feed descomprimido passa de " + (max / 1_000_000) + " MB");
            }
        }
    }
}
