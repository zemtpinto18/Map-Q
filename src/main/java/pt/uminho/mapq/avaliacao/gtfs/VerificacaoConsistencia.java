package pt.uminho.mapq.avaliacao.gtfs;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/**
 * UC2.4 Validar consistência: referências entre ficheiros (falha Importante) e registos duplicados (Aviso),
 * como no M1, e a ordem dos horários.
 */
public final class VerificacaoConsistencia implements VerificacaoGtfs {

    @Override
    public Dimensao dimensao() {
        return Dimensao.CONSISTENCIA;
    }

    @Override
    public List<Falha> verificar(FeedGtfs feed, RegrasQualidade regras) {
        Coletor c = new Coletor(regras);
        Set<String> stops = ids(feed, "stops.txt", "stop_id", c);
        Set<String> routes = ids(feed, "routes.txt", "route_id", c);
        Set<String> trips = ids(feed, "trips.txt", "trip_id", c);
        Set<String> servicos = new HashSet<>();
        feed.linhas("calendar.txt").forEach(l -> servicos.add(l.get("service_id")));
        feed.linhas("calendar_dates.txt").forEach(l -> servicos.add(l.get("service_id")));

        List<Map<String, String>> tl = feed.linhas("trips.txt");
        for (int i = 0; i < tl.size(); i++) {
            Map<String, String> t = tl.get(i);
            int linha = FeedGtfs.Tabela.linhaNoFicheiro(i);
            if (!routes.contains(t.get("route_id"))) {
                c.add(Falha.importante(Dimensao.CONSISTENCIA, "K01", "trips.txt", linha,
                        "A viagem " + t.get("trip_id") + " refere uma linha inexistente: " + t.get("route_id")));
            }
            if (!servicos.contains(t.get("service_id"))) {
                c.add(Falha.importante(Dimensao.CONSISTENCIA, "K02", "trips.txt", linha,
                        "A viagem " + t.get("trip_id") + " refere um serviço sem calendário: " + t.get("service_id")));
            }
        }
        Set<String> viagensComHorario = new HashSet<>();
        List<Map<String, String>> st = feed.linhas("stop_times.txt");
        String viagemAnterior = null;
        String sequenciaAnterior = null;
        for (int i = 0; i < st.size(); i++) {
            Map<String, String> s = st.get(i);
            int linha = FeedGtfs.Tabela.linhaNoFicheiro(i);
            viagensComHorario.add(s.get("trip_id"));
            // UC2.4, passo 2: registos duplicados são Aviso (M1). Compara com a linha anterior, como os
            // horários de uma viagem vêm seguidos, sem guardar todas as combinações em memória.
            if (s.get("trip_id") != null && s.get("trip_id").equals(viagemAnterior)
                    && s.get("stop_sequence") != null && s.get("stop_sequence").equals(sequenciaAnterior)) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "K08", "stop_times.txt", linha,
                        "Registo duplicado: a viagem " + s.get("trip_id") + " repete o stop_sequence "
                                + s.get("stop_sequence")));
            }
            viagemAnterior = s.get("trip_id");
            sequenciaAnterior = s.get("stop_sequence");
            if (!trips.contains(s.get("trip_id"))) {
                c.add(Falha.importante(Dimensao.CONSISTENCIA, "K03", "stop_times.txt", linha,
                        "Horário de uma viagem inexistente: " + s.get("trip_id")));
            }
            if (!stops.contains(s.get("stop_id"))) {
                c.add(Falha.importante(Dimensao.CONSISTENCIA, "K04", "stop_times.txt", linha,
                        "Horário numa paragem inexistente: " + s.get("stop_id")));
            }
            Integer chegada = segundos(s.get("arrival_time"));
            Integer partida = segundos(s.get("departure_time"));
            if (chegada != null && partida != null && partida < chegada) {
                c.add(Falha.importante(Dimensao.CONSISTENCIA, "K07", "stop_times.txt", linha,
                        "Partida antes da chegada na viagem " + s.get("trip_id")));
            }
        }
        // K09: paragens (location_type vazio ou 0) que nenhuma viagem usa; um só aviso com o total, para não encher o
        // relatório (dados reais da CIM do Ave: 4677 das 8469 paragens sem viagens)
        Set<String> usadas = new HashSet<>();
        st.forEach(s -> usadas.add(s.get("stop_id")));
        List<String> semViagens = new java.util.ArrayList<>();
        int paragens = 0;
        for (Map<String, String> s : feed.linhas("stops.txt")) {
            String tipo = s.getOrDefault("location_type", "");
            if (tipo == null || tipo.isEmpty() || tipo.equals("0")) {
                paragens++;
                if (!usadas.contains(s.get("stop_id"))) {
                    semViagens.add(s.get("stop_id"));
                }
            }
        }
        if (!semViagens.isEmpty()) {
            c.add(Falha.aviso(Dimensao.CONSISTENCIA, "K09", "stops.txt", 0, semViagens.size() + " de " + paragens
                    + " paragens não são usadas por nenhuma viagem (por exemplo: "
                    + String.join(", ", semViagens.subList(0, Math.min(5, semViagens.size()))) + ")"));
        }
        for (int i = 0; i < tl.size(); i++) {
            String trip = tl.get(i).get("trip_id");
            if (!viagensComHorario.contains(trip)) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "K05", "trips.txt", FeedGtfs.Tabela.linhaNoFicheiro(i),
                        "A viagem " + trip + " não tem horários"));
            }
        }
        return c.resultado();
    }

    private Set<String> ids(FeedGtfs feed, String ficheiro, String coluna, Coletor c) {
        Set<String> vistos = new HashSet<>();
        List<Map<String, String>> linhas = feed.linhas(ficheiro);
        for (int i = 0; i < linhas.size(); i++) {
            String id = linhas.get(i).get(coluna);
            if (id != null && !id.isEmpty() && !vistos.add(id)) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "K06", ficheiro, FeedGtfs.Tabela.linhaNoFicheiro(i),
                        "Registo duplicado: identificador repetido em " + coluna + ": " + id));
            }
        }
        return vistos;
    }

    static Integer segundos(String hora) {
        if (hora == null || !VerificacaoValores.HORA.matcher(hora).matches()) {
            return null;
        }
        String[] p = hora.split(":");
        return Integer.parseInt(p[0]) * 3600 + Integer.parseInt(p[1]) * 60 + Integer.parseInt(p[2]);
    }
}
