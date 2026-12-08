package pt.uminho.mapq.avaliacao.gtfs;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/** UC2.2 Validar valores: coordenadas, tipos, horas e datas dentro do domínio permitido. */
public final class VerificacaoValores implements VerificacaoGtfs {

    static final Pattern HORA = Pattern.compile("^([0-9]|[0-3][0-9]|4[0-7]):[0-5][0-9]:[0-5][0-9]$");
    static final DateTimeFormatter DATA = DateTimeFormatter.BASIC_ISO_DATE;
    /** Caixa aproximada da região do Minho (Viana do Castelo, Braga e envolvente). */
    public static final double LAT_MIN = 41.25, LAT_MAX = 42.20, LON_MIN = -8.95, LON_MAX = -7.85;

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
                        "A paragem " + s.get("stop_id") + " fica fora do território do Pentágono Urbano (M1, UC2.2)"));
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
        verificarDatas(feed, "calendar.txt", List.of("start_date", "end_date"), c);
        verificarDatas(feed, "calendar_dates.txt", List.of("date"), c);
        return c.resultado();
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
