package pt.uminho.mapq.avaliacao.gtfs;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/** UC2.2 Validar valores: coordenadas, tipos, horas e datas dentro do domínio permitido. */
public final class VerificacaoValores implements VerificacaoGtfs {

    static final Pattern HORA = Pattern.compile("^([0-9]|[0-3][0-9]|4[0-7]):[0-5][0-9]:[0-5][0-9]$");
    static final DateTimeFormatter DATA = DateTimeFormatter.BASIC_ISO_DATE;
    /**
     * Território aceite (V02 e as regras iguais dos outros formatos): a caixa da região do Minho (latitude 41,25 a
     * 42,20; longitude -8,95 a -7,85) com uma margem de cerca de 50 km, porque as linhas intermunicipais reais vão ao
     * Porto, a Vila Real e às serras (dados reais da CIM do Ave). Apanha os erros grosseiros: coordenadas trocadas,
     * o ponto (0,0), uma paragem em Lisboa.
     */
    public static final double LAT_MIN = 40.80, LAT_MAX = 42.65, LON_MIN = -9.55, LON_MAX = -7.25;
    /** V07: velocidade a partir da qual o troço entre duas paragens seguidas é impossível para um autocarro. */
    static final double VELOCIDADE_MAXIMA_KMH = 150;

    @Override
    public Dimensao dimensao() {
        return Dimensao.VALORES;
    }

    @Override
    public List<Falha> verificar(FeedGtfs feed, RegrasQualidade regras) {
        Coletor c = new Coletor(regras);
        List<Map<String, String>> stops = feed.linhas("stops.txt");
        for (int i = 0; i < stops.size(); i++) {
            Map<String, String> s = stops.get(i);
            int linha = FeedGtfs.Tabela.linhaNoFicheiro(i);
            Double lat = numero(s.get("stop_lat"));
            Double lon = numero(s.get("stop_lon"));
            if (lat == null || lon == null || lat < -90 || lat > 90 || lon < -180 || lon > 180) {
                if (!vazio(s.get("stop_lat")) || !vazio(s.get("stop_lon"))) {
                    c.add(Falha.importante(Dimensao.VALORES, "V01", "stops.txt", linha,
                            "Coordenadas inválidas na paragem " + s.get("stop_id")));
                }
            } else if (lat < LAT_MIN || lat > LAT_MAX || lon < LON_MIN || lon > LON_MAX) {
                c.add(Falha.importante(Dimensao.VALORES, "V02", "stops.txt", linha,
                        "A paragem " + s.get("stop_id") + " fica longe do território do Pentágono Urbano (M1, UC2.2)"));
            }
        }
        List<Map<String, String>> routes = feed.linhas("routes.txt");
        for (int i = 0; i < routes.size(); i++) {
            String tipo = routes.get(i).get("route_type");
            if (!vazio(tipo) && !tipoValido(tipo)) {
                c.add(Falha.importante(Dimensao.VALORES, "V03", "routes.txt", FeedGtfs.Tabela.linhaNoFicheiro(i),
                        "route_type inválido: " + tipo));
            }
        }
        List<Map<String, String>> st = feed.linhas("stop_times.txt");
        for (int i = 0; i < st.size(); i++) {
            Map<String, String> l = st.get(i);
            int linha = FeedGtfs.Tabela.linhaNoFicheiro(i);
            for (String col : List.of("arrival_time", "departure_time")) {
                String h = l.get(col);
                if (!vazio(h) && !HORA.matcher(h).matches()) {
                    c.add(Falha.importante(Dimensao.VALORES, "V04", "stop_times.txt", linha, "Hora inválida em " + col + ": " + h));
                }
            }
            String seq = l.get("stop_sequence");
            if (!vazio(seq) && !seq.matches("\\d+")) {
                c.add(Falha.importante(Dimensao.VALORES, "V06", "stop_times.txt", linha, "stop_sequence não é um inteiro: " + seq));
            }
        }
        verificarVelocidades(stops, st, c);
        verificarDatas(feed, "calendar.txt", List.of("start_date", "end_date"), c);
        verificarDatas(feed, "calendar_dates.txt", List.of("date"), c);
        return c.resultado();
    }

    /**
     * V07: entre duas paragens seguidas da mesma viagem, a distância a dividir pelo tempo não pode passar de 150 km/h.
     * O tempo conta no mínimo 1 minuto, porque muitas horas vêm arredondadas ao minuto (duas paragens perto podem ter
     * a mesma hora). Apanha paragens mal posicionadas ou horas erradas (dados reais: 39 km em 2 segundos).
     */
    private void verificarVelocidades(List<Map<String, String>> stops, List<Map<String, String>> st, Coletor c) {
        Map<String, double[]> pos = new HashMap<>();
        for (Map<String, String> s : stops) {
            Double lat = numero(s.get("stop_lat"));
            Double lon = numero(s.get("stop_lon"));
            if (lat != null && lon != null) {
                pos.put(s.get("stop_id"), new double[] {lat, lon});
            }
        }
        Map<String, List<Integer>> porViagem = new LinkedHashMap<>();
        for (int i = 0; i < st.size(); i++) {
            String seq = st.get(i).get("stop_sequence");
            if (seq != null && seq.matches("\\d{1,9}")) {
                porViagem.computeIfAbsent(st.get(i).get("trip_id"), k -> new ArrayList<>()).add(i);
            }
        }
        for (Map.Entry<String, List<Integer>> v : porViagem.entrySet()) {
            List<Integer> ix = v.getValue();
            ix.sort(Comparator.comparingInt(i -> Integer.parseInt(st.get(i).get("stop_sequence"))));
            for (int k = 1; k < ix.size(); k++) {
                Map<String, String> a = st.get(ix.get(k - 1));
                Map<String, String> b = st.get(ix.get(k));
                Integer partida = VerificacaoConsistencia.segundos(a.get("departure_time"));
                Integer chegada = VerificacaoConsistencia.segundos(b.get("arrival_time"));
                double[] pa = pos.get(a.get("stop_id"));
                double[] pb = pos.get(b.get("stop_id"));
                if (partida == null || chegada == null || pa == null || pb == null || chegada < partida) {
                    continue;
                }
                double km = distanciaKm(pa, pb);
                int tempo = chegada - partida;
                double kmh = km / Math.max(tempo, 60) * 3600;
                if (kmh > VELOCIDADE_MAXIMA_KMH) {
                    c.add(Falha.importante(Dimensao.VALORES, "V07", "stop_times.txt", FeedGtfs.Tabela.linhaNoFicheiro(ix.get(k)),
                            String.format(Locale.ROOT, "Velocidade impossível na viagem %s: %.1f km entre %s e %s em %d s "
                                    + "(mais de %.0f km/h)", v.getKey(), km, a.get("stop_id"), b.get("stop_id"), tempo,
                                    VELOCIDADE_MAXIMA_KMH)));
                }
            }
        }
    }

    static double distanciaKm(double[] a, double[] b) {
        double la1 = Math.toRadians(a[0]), la2 = Math.toRadians(b[0]);
        double dla = la2 - la1, dlo = Math.toRadians(b[1] - a[1]);
        double h = Math.sin(dla / 2) * Math.sin(dla / 2) + Math.cos(la1) * Math.cos(la2) * Math.sin(dlo / 2) * Math.sin(dlo / 2);
        return 2 * 6371.0 * Math.asin(Math.sqrt(h));
    }

    private void verificarDatas(FeedGtfs feed, String ficheiro, List<String> colunas, Coletor c) {
        List<Map<String, String>> linhas = feed.linhas(ficheiro);
        for (int i = 0; i < linhas.size(); i++) {
            for (String col : colunas) {
                String v = linhas.get(i).get(col);
                if (!vazio(v) && data(v) == null) {
                    c.add(Falha.importante(Dimensao.VALORES, "V05", ficheiro, FeedGtfs.Tabela.linhaNoFicheiro(i),
                            "Data inválida em " + col + ": " + v + " (formato AAAAMMDD)"));
                }
            }
        }
    }

    static boolean tipoValido(String tipo) {
        try {
            int t = Integer.parseInt(tipo);
            return (t >= 0 && t <= 7) || t == 11 || t == 12 || (t >= 100 && t <= 1702);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static Double numero(String v) {
        try {
            return vazio(v) ? null : Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static LocalDate data(String v) {
        try {
            return LocalDate.parse(v, DATA);
        } catch (DateTimeParseException | NullPointerException e) {
            return null;
        }
    }

    static boolean vazio(String v) {
        return v == null || v.isEmpty();
    }
}
