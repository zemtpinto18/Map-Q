package pt.uminho.mapq.avaliacao;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;

/**
 * As regras de validação que o MAP-Q verifica, com o código usado pelos validadores (UC2.1 a UC2.5). É a lista
 * que o Gestor do Pentágono vê no ecrã de regras para ligar ou desligar cada uma (UC11.4).
 *
 * Uma regra é obrigatória, e não se pode desligar (UC11.4, fluxo 2a), quando é exigida pelo standard do formato
 * (as Bloqueantes: sem elas o ficheiro não se consegue ler nem usar) ou quando vem de uma regra de negócio do M1
 * (A01 da RN01, A02 da RN10 e F06 da RN07).
 */
public final class CatalogoRegras {

    /** Formatos de ficheiro com regras próprias. */
    public static final List<String> FORMATOS = List.of("GTFS", "GEOJSON", "CSV", "KML");

    /**
     * Uma regra de validação.
     *
     * @param codigo      código da regra, igual ao das falhas (ex.: K04)
     * @param descricao   o que a regra verifica, em poucas palavras
     * @param dimensao    dimensão de qualidade
     * @param gravidade   gravidade das falhas desta regra
     * @param formatos    formatos onde a regra se aplica
     * @param obrigatoria motivo por que não se pode desligar, ou nulo se se pode
     */
    public record Regra(String codigo, String descricao, Dimensao dimensao, Gravidade gravidade, List<String> formatos,
                        String obrigatoria) {

        public boolean podeDesligar() {
            return obrigatoria == null;
        }
    }

    private static final String STANDARD = "Exigida pelo standard do formato";
    private static final Map<String, Regra> REGRAS = new LinkedHashMap<>();

    static {
        List<String> gtfs = List.of("GTFS");
        List<String> todos = FORMATOS;
        // GTFS (Google Transit Feed Specification)
        r("C01", "ZIP ilegível", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, gtfs);
        r("C02", "ficheiro obrigatório em falta", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, gtfs);
        r("C03", "sem calendário", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, gtfs);
        r("C04", "coluna obrigatória em falta", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, gtfs);
        r("C05", "valor obrigatório vazio", Dimensao.COMPLETUDE, Gravidade.IMPORTANTE, gtfs);
        r("C06", "ficheiro sem dados", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, gtfs);
        r("V01", "coordenadas inválidas", Dimensao.VALORES, Gravidade.IMPORTANTE, gtfs);
        r("V02", "paragem longe do território do Pentágono Urbano (mais de cerca de 50 km)", Dimensao.VALORES, Gravidade.IMPORTANTE, gtfs);
        r("V03", "route_type inválido", Dimensao.VALORES, Gravidade.IMPORTANTE, gtfs);
        r("V04", "hora inválida", Dimensao.VALORES, Gravidade.IMPORTANTE, gtfs);
        r("V05", "data inválida", Dimensao.VALORES, Gravidade.IMPORTANTE, gtfs);
        r("V06", "stop_sequence não é um número inteiro", Dimensao.VALORES, Gravidade.IMPORTANTE, gtfs);
        r("V07", "velocidade impossível entre paragens seguidas (mais de 150 km/h)", Dimensao.VALORES, Gravidade.IMPORTANTE, gtfs);
        r("A03", "validade indeterminada", Dimensao.ATUALIDADE, Gravidade.IMPORTANTE, gtfs);
        r("K01", "linha inexistente", Dimensao.CONSISTENCIA, Gravidade.IMPORTANTE, gtfs);
        r("K02", "serviço sem calendário", Dimensao.CONSISTENCIA, Gravidade.IMPORTANTE, gtfs);
        r("K03", "viagem inexistente", Dimensao.CONSISTENCIA, Gravidade.IMPORTANTE, gtfs);
        r("K04", "paragem inexistente", Dimensao.CONSISTENCIA, Gravidade.IMPORTANTE, gtfs);
        r("K05", "viagem sem horários", Dimensao.CONSISTENCIA, Gravidade.AVISO, gtfs);
        r("K06", "identificador repetido", Dimensao.CONSISTENCIA, Gravidade.AVISO, gtfs);
        r("K07", "partida antes da chegada", Dimensao.CONSISTENCIA, Gravidade.IMPORTANTE, gtfs);
        r("K08", "horário repetido", Dimensao.CONSISTENCIA, Gravidade.AVISO, gtfs);
        r("K09", "paragens sem viagens", Dimensao.CONSISTENCIA, Gravidade.AVISO, gtfs);
        r("F01", "fuso horário inválido", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, gtfs);
        r("F02", "URL inválido", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, gtfs);
        r("F03", "sem feed_info.txt", Dimensao.CONFORMIDADE, Gravidade.AVISO, gtfs);
        r("F04", "falta agency_id com vários operadores", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, gtfs);
        r("F05", "linha sem nome", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, gtfs);
        // GeoJSON (RFC 7946)
        List<String> geo = List.of("GEOJSON");
        r("G01", "não é JSON", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, geo);
        r("G03", "sem elementos", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, geo);
        r("G04", "elemento sem geometria", Dimensao.COMPLETUDE, Gravidade.IMPORTANTE, geo);
        r("G05", "elemento sem identificador nem nome", Dimensao.COMPLETUDE, Gravidade.AVISO, geo);
        r("G06", "coordenadas inválidas", Dimensao.VALORES, Gravidade.IMPORTANTE, geo);
        r("G07", "longe do território do Pentágono Urbano (mais de cerca de 50 km)", Dimensao.VALORES, Gravidade.IMPORTANTE, geo);
        r("G08", "identificador repetido", Dimensao.CONSISTENCIA, Gravidade.AVISO, geo);
        r("G09", "elemento repetido", Dimensao.CONSISTENCIA, Gravidade.AVISO, geo);
        r("G02", "não é uma FeatureCollection", Dimensao.CONFORMIDADE, Gravidade.BLOQUEANTE, geo);
        r("G10", "geometria desconhecida", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, geo);
        r("G11", "elemento que não é Feature", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, geo);
        r("G12", "membro crs (não faz parte da RFC 7946)", Dimensao.CONFORMIDADE, Gravidade.AVISO, geo);
        // CSV (RFC 4180)
        List<String> csv = List.of("CSV");
        r("S01", "sem dados", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, csv);
        r("S03", "valor em falta", Dimensao.COMPLETUDE, Gravidade.IMPORTANTE, csv);
        r("S11", "coluna sem dados em nenhuma linha (campo opcional por usar)", Dimensao.COMPLETUDE, Gravidade.AVISO, csv);
        r("S04", "hora inválida", Dimensao.VALORES, Gravidade.IMPORTANTE, csv);
        r("S05", "coordenadas inválidas", Dimensao.VALORES, Gravidade.IMPORTANTE, csv);
        r("S06", "texto numa coluna numérica", Dimensao.VALORES, Gravidade.IMPORTANTE, csv);
        r("S10", "longe do território do Pentágono Urbano (mais de cerca de 50 km)", Dimensao.VALORES, Gravidade.IMPORTANTE, csv);
        r("S02", "número de colunas diferente do cabeçalho", Dimensao.CONSISTENCIA, Gravidade.IMPORTANTE, csv);
        r("S07", "linha repetida", Dimensao.CONSISTENCIA, Gravidade.AVISO, csv);
        r("S08", "coluna sem nome ou repetida", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, csv);
        r("S09", "não está em UTF-8", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, csv);
        // KML (OGC KML 2.2)
        List<String> kml = List.of("KML");
        r("M01", "não é XML", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, kml);
        r("M02", "sem Placemark", Dimensao.COMPLETUDE, Gravidade.BLOQUEANTE, kml);
        r("M03", "elemento sem geometria", Dimensao.COMPLETUDE, Gravidade.IMPORTANTE, kml);
        r("M04", "elemento sem nome", Dimensao.COMPLETUDE, Gravidade.AVISO, kml);
        r("M05", "coordenadas inválidas", Dimensao.VALORES, Gravidade.IMPORTANTE, kml);
        r("M06", "longe do território do Pentágono Urbano (mais de cerca de 50 km)", Dimensao.VALORES, Gravidade.IMPORTANTE, kml);
        r("M07", "identificador repetido", Dimensao.CONSISTENCIA, Gravidade.AVISO, kml);
        r("M10", "elemento repetido", Dimensao.CONSISTENCIA, Gravidade.AVISO, kml);
        r("M08", "a raiz não é <kml>", Dimensao.CONFORMIDADE, Gravidade.BLOQUEANTE, kml);
        r("M09", "sem o espaço de nomes do KML 2.2", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, kml);
        // comuns a todos os formatos
        REGRAS.put("A01", new Regra("A01", "dados expirados", Dimensao.ATUALIDADE, Gravidade.IMPORTANTE, todos,
                "Regra de negócio RN01 (selo Desatualizado)"));
        REGRAS.put("A02", new Regra("A02", "dados a expirar em breve", Dimensao.ATUALIDADE, Gravidade.AVISO, todos,
                "Regra de negócio RN10 (aviso preventivo; o prazo muda-se no passo 2)"));
        REGRAS.put("F06", new Regra("F06", "dataset sem licença", Dimensao.CONFORMIDADE, Gravidade.IMPORTANTE, todos,
                "Regra de negócio RN07"));
        r("P01", "não foi possível validar o ficheiro", Dimensao.CONFORMIDADE, Gravidade.BLOQUEANTE, todos);
        r("P02", "ficheiro demasiado grande para validar", Dimensao.CONFORMIDADE, Gravidade.BLOQUEANTE, todos);
    }

    private CatalogoRegras() {
    }

    private static void r(String codigo, String descricao, Dimensao d, Gravidade g, List<String> formatos) {
        // as Bloqueantes são as que o standard do formato exige: sem elas o ficheiro não se pode usar (RN05)
        REGRAS.put(codigo, new Regra(codigo, descricao, d, g, formatos, g == Gravidade.BLOQUEANTE ? STANDARD : null));
    }

    /** Todas as regras, pela ordem do formato e da dimensão. */
    public static List<Regra> todas() {
        return Collections.unmodifiableList(new ArrayList<>(REGRAS.values()));
    }

    public static Optional<Regra> regra(String codigo) {
        return Optional.ofNullable(REGRAS.get(codigo));
    }

    /** Se uma regra é obrigatória (não se pode desligar). Um código desconhecido nunca é desligado. */
    public static boolean obrigatoria(String codigo) {
        Regra r = REGRAS.get(codigo);
        return r == null || !r.podeDesligar();
    }
}
