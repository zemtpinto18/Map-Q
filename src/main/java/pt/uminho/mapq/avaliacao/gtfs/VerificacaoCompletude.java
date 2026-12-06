package pt.uminho.mapq.avaliacao.gtfs;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/** UC2.1 Validar completude: ficheiros, colunas e valores obrigatórios. */
public final class VerificacaoCompletude implements VerificacaoGtfs {

    /** Ficheiros obrigatórios e as suas colunas obrigatórias (especificação GTFS). */
    static final Map<String, List<String>> OBRIGATORIOS = new LinkedHashMap<>();
    static final List<String> COLUNAS_CALENDAR = List.of("service_id", "monday", "tuesday", "wednesday", "thursday",
            "friday", "saturday", "sunday", "start_date", "end_date");
    static final List<String> COLUNAS_CALENDAR_DATES = List.of("service_id", "date", "exception_type");

    static {
        OBRIGATORIOS.put("agency.txt", List.of("agency_name", "agency_url", "agency_timezone"));
        OBRIGATORIOS.put("stops.txt", List.of("stop_id", "stop_name", "stop_lat", "stop_lon"));
        OBRIGATORIOS.put("routes.txt", List.of("route_id", "route_type"));
        OBRIGATORIOS.put("trips.txt", List.of("route_id", "service_id", "trip_id"));
        OBRIGATORIOS.put("stop_times.txt", List.of("trip_id", "stop_id", "stop_sequence", "arrival_time", "departure_time"));
    }

    @Override
    public Dimensao dimensao() {
        return Dimensao.COMPLETUDE;
    }

    @Override
    public List<Falha> verificar(FeedGtfs feed, RegrasQualidade regras) {
        Coletor c = new Coletor(regras);
        OBRIGATORIOS.forEach((ficheiro, colunas) -> verificarTabela(feed, ficheiro, colunas, true, c));
        boolean temCalendar = feed.tem("calendar.txt");
        boolean temDates = feed.tem("calendar_dates.txt");
        if (!temCalendar && !temDates) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "C03", "calendar.txt",
                    "Falta o calendário: é obrigatório o calendar.txt ou o calendar_dates.txt"));
        }
        if (temCalendar) {
            verificarTabela(feed, "calendar.txt", COLUNAS_CALENDAR, false, c);
        }
        if (temDates) {
            verificarTabela(feed, "calendar_dates.txt", COLUNAS_CALENDAR_DATES, false, c);
        }
        return c.resultado();
    }

    private void verificarTabela(FeedGtfs feed, String ficheiro, List<String> colunas, boolean exigeLinhas, Coletor c) {
        if (!feed.tem(ficheiro)) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "C02", ficheiro, "Falta o ficheiro obrigatório " + ficheiro));
            return;
        }
        FeedGtfs.Tabela t = feed.tabela(ficheiro);
        boolean faltaColuna = false;
        for (String col : colunas) {
            if (!t.temColuna(col)) {
                faltaColuna = true;
                c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "C04", ficheiro, "Falta a coluna obrigatória " + col));
            }
        }
        if (exigeLinhas && t.linhas().isEmpty()) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "C06", ficheiro, "O ficheiro " + ficheiro + " não tem dados"));
        }
        if (faltaColuna) {
            return;
        }
        for (int i = 0; i < t.linhas().size(); i++) {
            Map<String, String> l = t.linhas().get(i);
            for (String col : colunas) {
                if (l.getOrDefault(col, "").isEmpty()) {
                    c.add(Falha.importante(Dimensao.COMPLETUDE, "C05", ficheiro, FeedGtfs.Tabela.linhaNoFicheiro(i),
                            "Valor obrigatório vazio na coluna " + col));
                }
            }
        }
    }
}
