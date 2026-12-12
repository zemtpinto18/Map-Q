package pt.uminho.mapq.avaliacao;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.fasterxml.jackson.databind.JsonNode;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoGtfs.Coletor;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoValores;

/**
 * Regras partilhadas pelas rotas de GeoJSON, CSV e KML (DC3): a atualidade (UC2.3, RN01 e RN10, com as mesmas
 * regras do GTFS), as coordenadas (UC2.2, a mesma caixa do território do Pentágono Urbano da regra V02) e a
 * leitura de datas e números.
 */
public final class VerificacoesComuns {

    /** Nomes aceites para a data de fim de validade, em qualquer formato. */
    public static final Set<String> VALIDADE = Set.of("valido_ate", "valida_ate", "fim_validade", "valid_until", "end_date");
    public static final Pattern HORA = Pattern.compile("^([01]?[0-9]|2[0-9]|3[0-9]|4[0-7]):[0-5][0-9](:[0-5][0-9])?$");
    public static final Pattern NUMERO = Pattern.compile("^-?[0-9]+([.,][0-9]+)?$");

    private VerificacoesComuns() {
    }

    /** UC2.3 com as mesmas regras do GTFS: expirado (RN01, conta como Desatualizado) ou a expirar (RN10). */
    public static void atualidade(Coletor c, LocalDate validade, RegrasQualidade regras, LocalDate hoje, String ficheiro) {
        if (validade == null) {
            return;
        }
        if (validade.isBefore(hoje)) {
            c.add(Falha.importante(Dimensao.ATUALIDADE, ClassificadorQualidade.REGRA_EXPIRADO, ficheiro, 0,
                    "Os dados deixaram de ser válidos em " + validade + " (RN01)"));
        } else if (!validade.isAfter(hoje.plusDays(regras.diasAvisoExpiracao()))) {
            c.add(Falha.aviso(Dimensao.ATUALIDADE, ClassificadorQualidade.REGRA_A_EXPIRAR, ficheiro, 0,
                    "Os dados deixam de ser válidos em " + validade + ", dentro de " + regras.diasAvisoExpiracao()
                    + " dias (RN10)"));
        }
    }

    /** UC2.2: coordenadas válidas (WGS84) e dentro do território do Pentágono Urbano, como a regra V02 do GTFS. */
    public static void verificarPosicoes(Coletor c, List<double[]> pos, String ficheiro, int linha, String quem,
                                          String regraInvalida, String regraFora) {
        boolean fora = false;
        for (double[] p : pos) {
            double lon = p[0];
            double lat = p[1];
            if (Double.isNaN(lon) || Double.isNaN(lat) || lat < -90 || lat > 90 || lon < -180 || lon > 180) {
                c.add(Falha.importante(Dimensao.VALORES, regraInvalida, ficheiro, linha, quem + " tem coordenadas inválidas"));
                return;
            }
            fora |= lat < VerificacaoValores.LAT_MIN || lat > VerificacaoValores.LAT_MAX
                    || lon < VerificacaoValores.LON_MIN || lon > VerificacaoValores.LON_MAX;
        }
        if (fora) {
            c.add(Falha.importante(Dimensao.VALORES, regraFora, ficheiro, linha,
                    quem + " fica longe do território do Pentágono Urbano (M1, UC2.2)"));
        }
    }

    public static String texto(JsonNode n, Set<String> nomes) {
        if (n == null || !n.isObject()) {
            return null;
        }
        for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> e = it.next();
            if (nomes.contains(e.getKey().toLowerCase(Locale.ROOT)) && e.getValue().isValueNode()) {
                return e.getValue().asText();
            }
        }
        return null;
    }

    public static String primeiroTexto(JsonNode n, String... nomes) {
        for (String nome : nomes) {
            if (n.hasNonNull(nome) && !n.get(nome).asText().isBlank()) {
                return n.get(nome).asText();
            }
        }
        return null;
    }

    public static String filho(Element e, String nome) {
        for (Node f = e.getFirstChild(); f != null; f = f.getNextSibling()) {
            if (nome.equals(f.getLocalName())) {
                return f.getTextContent().trim();
            }
        }
        return null;
    }

    /** Datas em AAAA-MM-DD (também com hora, como no KML) ou AAAAMMDD, como no GTFS. */
    public static LocalDate data(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.trim();
        try {
            if (t.matches("\\d{8}")) {
                return LocalDate.parse(t, DateTimeFormatter.BASIC_ISO_DATE);
            }
            return LocalDate.parse(t.length() >= 10 ? t.substring(0, 10) : t);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public static LocalDate max(LocalDate a, LocalDate b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }

    public static Double numero(String s) {
        try {
            return Double.valueOf(s.trim().replace(',', '.'));
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static int indice(String[] cab, String... nomes) {
        Map<String, Integer> pos = new HashMap<>();
        for (int j = 0; j < cab.length; j++) {
            pos.putIfAbsent(cab[j], j);
        }
        for (String n : nomes) {
            if (pos.containsKey(n)) {
                return pos.get(n);
            }
        }
        return -1;
    }
}
