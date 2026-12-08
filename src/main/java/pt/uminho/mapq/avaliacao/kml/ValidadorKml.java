package pt.uminho.mapq.avaliacao.kml;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.RegrasQualidade;
import pt.uminho.mapq.avaliacao.VerificacoesComuns;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoGtfs.Coletor;

/**
 * Rota KML (DC3): as cinco verificações (UC2.1 a UC2.5) com as regras do OGC KML 2.2. Ver a tabela de regras no
 * README (M01 a M10, A01 e A02).
 */
public final class ValidadorKml {


    private ValidadorKml() {
    }

    public static List<Falha> validar(byte[] dados, RegrasQualidade regras, LocalDate hoje) {
        Coletor c = new Coletor(regras);
        Document doc;
        try {
            DocumentBuilderFactory fab = DocumentBuilderFactory.newInstance();
            fab.setNamespaceAware(true);
            fab.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            doc = fab.newDocumentBuilder().parse(new ByteArrayInputStream(dados));
        } catch (Exception e) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "M01", "", "O KML não é XML válido"));
            return c.resultado();
        }
        // UC2.5: elemento raiz e espaço de nomes do KML 2.2
        Element raiz = doc.getDocumentElement();
        if (!"kml".equals(raiz.getLocalName())) {
            c.add(Falha.bloqueante(Dimensao.CONFORMIDADE, "M08", "", "O elemento principal tem de ser <kml>"));
            return c.resultado();
        }
        if (!"http://www.opengis.net/kml/2.2".equals(raiz.getNamespaceURI())) {
            c.add(Falha.importante(Dimensao.CONFORMIDADE, "M09", "", 0,
                    "O KML não usa o espaço de nomes do OGC KML 2.2 (http://www.opengis.net/kml/2.2)"));
        }
        NodeList placemarks = doc.getElementsByTagNameNS("*", "Placemark");
        // UC2.1
        if (placemarks.getLength() == 0) {
            c.add(Falha.bloqueante(Dimensao.COMPLETUDE, "M02", "", "O KML não tem elementos (Placemark)"));
            return c.resultado();
        }
        LocalDate validade = null;
        Set<String> ids = new HashSet<>();
        Set<String> iguais = new HashSet<>();
        for (int i = 0; i < placemarks.getLength(); i++) {
            Element p = (Element) placemarks.item(i);
            int n = i + 1;
            String nome = VerificacoesComuns.filho(p, "name");
            if (nome == null || nome.isBlank()) {
                c.add(Falha.aviso(Dimensao.COMPLETUDE, "M04", "", n, "O elemento " + n + " (Placemark) não tem nome"));
            }
            NodeList coords = p.getElementsByTagNameNS("*", "coordinates");
            if (coords.getLength() == 0) {
                c.add(Falha.importante(Dimensao.COMPLETUDE, "M03", "", n, "O elemento " + n + " não tem geometria"));
            }
            // UC2.2: "lon,lat[,alt]" separados por espaços
            StringBuilder todas = new StringBuilder();
            for (int k = 0; k < coords.getLength(); k++) {
                String t = coords.item(k).getTextContent().trim();
                todas.append(t).append(' ');
                List<double[]> pos = new ArrayList<>();
                for (String tuplo : t.split("\\s+")) {
                    if (tuplo.isBlank()) {
                        continue;
                    }
                    String[] parte = tuplo.split(",");
                    Double lon = parte.length >= 2 ? VerificacoesComuns.numero(parte[0]) : null;
                    Double lat = parte.length >= 2 ? VerificacoesComuns.numero(parte[1]) : null;
                    pos.add(new double[] {lon == null ? Double.NaN : lon, lat == null ? Double.NaN : lat});
                }
                VerificacoesComuns.verificarPosicoes(c, pos, "", n, "O elemento " + (nome == null ? n : nome), "M05", "M06");
            }
            // UC2.4: identificadores e elementos repetidos
            String id = p.getAttribute("id");
            if (!id.isEmpty() && !ids.add(id)) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "M07", "", n, "O identificador " + id + " aparece repetido"));
            }
            if (!iguais.add(nome + "|" + todas)) {
                c.add(Falha.aviso(Dimensao.CONSISTENCIA, "M10", "", n, "O elemento " + n + " é igual a um elemento anterior"));
            }
        }
        // UC2.3: TimeSpan/end ou um dado "valido_ate" (ExtendedData)
        NodeList fins = doc.getElementsByTagNameNS("*", "end");
        for (int k = 0; k < fins.getLength(); k++) {
            if ("TimeSpan".equals(fins.item(k).getParentNode().getLocalName())) {
                validade = VerificacoesComuns.max(validade, VerificacoesComuns.data(fins.item(k).getTextContent().trim()));
            }
        }
        NodeList extras = doc.getElementsByTagNameNS("*", "Data");
        for (int k = 0; k < extras.getLength(); k++) {
            Element d = (Element) extras.item(k);
            if (VerificacoesComuns.VALIDADE.contains(d.getAttribute("name").toLowerCase(Locale.ROOT))) {
                validade = VerificacoesComuns.max(validade, VerificacoesComuns.data(VerificacoesComuns.filho(d, "value")));
            }
        }
        VerificacoesComuns.atualidade(c, validade, regras, hoje, "");
        return c.resultado();
    }
}
