package pt.uminho.mapq.avaliacao;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.dataformat.JsonLibrary;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.avaliacao.gtfs.FeedGtfs;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoAtualidade;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoCompletude;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoConformidade;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoConsistencia;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoGtfs;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoValores;
import pt.uminho.mapq.avaliacao.outros.ValidadoresSimples;
import pt.uminho.mapq.comum.ArmazenamentoObjetos;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.Mensagens.EnvioRegistado;
import pt.uminho.mapq.comum.Mensagens.ValidacaoConcluida;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de validação ({P2}). Filter F3 Validar: {UC2.1.c} Motor de validação, que realiza os UC2.1 a UC2.5.
 *
 * Lê do tópico envios, encaminha cada envio para a rota do seu formato (DC3, content-based router) e, no fim,
 * grava os resultados (DC8) e publica validacaoConcluida no tópico validados. Dentro da rota GTFS, as cinco
 * verificações são filters em sequência; uma falha bloqueante de completude dispensa as restantes.
 */
public class RotasValidacao extends RouteBuilder {

    private static final String FALHAS = "falhas";
    private static final String BLOQUEANTE = "bloqueante";
    private static final String DADOS = "dados";
    private static final String FEED = "feed";

    private final BaseDados bd;
    private final ArmazenamentoObjetos arquivo;
    private final Clock relogio;

    public RotasValidacao(BaseDados bd, ArmazenamentoObjetos arquivo, Clock relogio) {
        this.bd = bd;
        this.arquivo = arquivo;
        this.relogio = relogio;
    }

    @Override
    public void configure() {
        from(Topicos.consumir(Topicos.ENVIOS, "mapq-validacao")).routeId("F3-validar")
                .unmarshal().json(JsonLibrary.Jackson, EnvioRegistado.class)
                .process(this::preparar)
                .log("A validar o envio ${exchangeProperty.idEnvio} (${exchangeProperty.formato})")
                // DC3: uma rota por formato
                .choice()
                    .when(exchangeProperty("formato").isEqualTo("GTFS")).to("direct:rota-gtfs")
                    .when(exchangeProperty("formato").isEqualTo("GEOJSON")).to("direct:rota-geojson")
                    .when(exchangeProperty("formato").isEqualTo("CSV")).to("direct:rota-csv")
                    .when(exchangeProperty("formato").isEqualTo("KML")).to("direct:rota-kml")
                .end()
                .process(this::concluir)
                .process(Topicos::prepararEnvio)
                .marshal().json()
                .to(Topicos.produzir(Topicos.VALIDADOS))
                .log("Validação concluída: ${exchangeProperty.resumo}");

        from("direct:rota-gtfs").routeId("rota-gtfs")
                .process(this::lerFeedGtfs)
                .process(passo(new VerificacaoCompletude()))
                .filter(exchangeProperty(BLOQUEANTE).isEqualTo(false))
                    .process(passo(new VerificacaoValores()))
                    .process(passo(new VerificacaoAtualidade(relogio)))
                    .process(passo(new VerificacaoConsistencia()))
                    .process(passo(new VerificacaoConformidade()))
                .end()
                .removeProperty(FEED);

        from("direct:rota-geojson").routeId("rota-geojson")
                .process(e -> acrescentar(e, ValidadoresSimples.geoJson(e.getProperty(DADOS, byte[].class))));
        from("direct:rota-csv").routeId("rota-csv")
                .process(e -> acrescentar(e, ValidadoresSimples.csv(e.getProperty(DADOS, byte[].class))));
        from("direct:rota-kml").routeId("rota-kml")
                .process(e -> acrescentar(e, ValidadoresSimples.kml(e.getProperty(DADOS, byte[].class))));
    }

    private void preparar(Exchange e) throws Exception {
        EnvioRegistado envio = e.getIn().getBody(EnvioRegistado.class);
        e.setProperty("envio", envio);
        e.setProperty("idEnvio", envio.id());
        e.setProperty("formato", envio.formato());
        e.setProperty("regras", bd.regrasAtivas());
        e.setProperty(FALHAS, new ArrayList<Falha>());
        e.setProperty(BLOQUEANTE, false);
        e.setProperty(DADOS, arquivo.ler(envio.referencia()));
    }

    private void lerFeedGtfs(Exchange e) {
        try {
            e.setProperty(FEED, FeedGtfs.ler(e.getProperty(DADOS, byte[].class)));
        } catch (IOException ex) {
            acrescentar(e, List.of(Falha.bloqueante(Dimensao.COMPLETUDE, "C01", "",
                    "O ficheiro não se consegue ler como ZIP: " + ex.getMessage())));
        }
    }

    /** Um filter da rota GTFS: aplica uma verificação e acrescenta as falhas. */
    private Processor passo(VerificacaoGtfs verificacao) {
        return e -> {
            FeedGtfs feed = e.getProperty(FEED, FeedGtfs.class);
            if (feed != null) {
                acrescentar(e, verificacao.verificar(feed, e.getProperty("regras", RegrasQualidade.class)));
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static void acrescentar(Exchange e, List<Falha> novas) {
        List<Falha> falhas = e.getProperty(FALHAS, List.class);
        falhas.addAll(novas);
        if (novas.stream().anyMatch(f -> f.gravidade() == Gravidade.BLOQUEANTE)) {
            e.setProperty(BLOQUEANTE, true);
        }
    }

    @SuppressWarnings("unchecked")
    private void concluir(Exchange e) throws Exception {
        EnvioRegistado envio = e.getProperty("envio", EnvioRegistado.class);
        RegrasQualidade regras = e.getProperty("regras", RegrasQualidade.class);
        List<Falha> falhas = e.getProperty(FALHAS, List.class);
        boolean bloqueante = e.getProperty(BLOQUEANTE, Boolean.class);
        // {UC2.1.d} Resultados de qualidade: só acrescentados, nunca alterados (DC8)
        bd.gravarResultados(envio.id(), regras.versao(), falhas);
        e.removeProperty(DADOS);
        e.setProperty("resumo", envio.id() + " com " + falhas.size() + " falhas" + (bloqueante ? " (bloqueante)" : ""));
        e.getIn().setBody(ValidacaoConcluida.de(envio, regras.versao(), falhas.size(), bloqueante));
    }
}
