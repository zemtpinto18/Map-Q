package pt.uminho.mapq.avaliacao.gtfs;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/** UC2.5 Validar conformidade com o standard: regras da especificação GTFS que não são de completude. */
public final class VerificacaoConformidade implements VerificacaoGtfs {

    @Override
    public Dimensao dimensao() {
        return Dimensao.CONFORMIDADE;
    }

    @Override
    public List<Falha> verificar(FeedGtfs feed, RegrasQualidade regras) {
        Coletor c = new Coletor(regras);
        List<Map<String, String>> ag = feed.linhas("agency.txt");
        for (int i = 0; i < ag.size(); i++) {
            Map<String, String> a = ag.get(i);
            int linha = FeedGtfs.Tabela.linhaNoFicheiro(i);
            String tz = a.get("agency_timezone");
            if (tz != null && !tz.isEmpty()) {
                try {
                    ZoneId.of(tz);
                } catch (DateTimeException e) {
                    c.add(Falha.importante(Dimensao.CONFORMIDADE, "F01", "agency.txt", linha, "Fuso horário inválido: " + tz));
                }
            }
            String url = a.get("agency_url");
            if (url != null && !url.isEmpty() && !url.matches("(?i)^https?://\\S+$")) {
                c.add(Falha.importante(Dimensao.CONFORMIDADE, "F02", "agency.txt", linha, "URL do operador inválido: " + url));
            }
        }
        if (ag.size() > 1) {
            FeedGtfs.Tabela routes = feed.tabela("routes.txt");
            if (routes != null && !routes.temColuna("agency_id")) {
                c.add(Falha.importante(Dimensao.CONFORMIDADE, "F04", "routes.txt", 0,
                        "Com vários operadores, o routes.txt tem de ter a coluna agency_id"));
            }
        }
        if (!feed.tem("feed_info.txt")) {
            c.add(Falha.aviso(Dimensao.CONFORMIDADE, "F03", "feed_info.txt", 0,
                    "Falta o feed_info.txt (recomendado: publicador, versão e validade do feed)"));
        }
        List<Map<String, String>> rt = feed.linhas("routes.txt");
        for (int i = 0; i < rt.size(); i++) {
            Map<String, String> r = rt.get(i);
            if (VerificacaoValores.vazio(r.get("route_short_name")) && VerificacaoValores.vazio(r.get("route_long_name"))) {
                c.add(Falha.importante(Dimensao.CONFORMIDADE, "F05", "routes.txt", FeedGtfs.Tabela.linhaNoFicheiro(i),
                        "A linha " + r.get("route_id") + " não tem route_short_name nem route_long_name"));
            }
        }
        return c.resultado();
    }
}
