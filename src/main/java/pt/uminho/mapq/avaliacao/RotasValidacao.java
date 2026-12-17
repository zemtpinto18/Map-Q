package pt.uminho.mapq.avaliacao;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.dataformat.JsonLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.avaliacao.csv.ValidadorCsv;
import pt.uminho.mapq.avaliacao.geojson.ValidadorGeoJson;
import pt.uminho.mapq.avaliacao.gtfs.FeedGtfs;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoAtualidade;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoCompletude;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoConformidade;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoConsistencia;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoGtfs;
import pt.uminho.mapq.avaliacao.gtfs.VerificacaoValores;
import pt.uminho.mapq.avaliacao.kml.ValidadorKml;
import pt.uminho.mapq.comum.ArmazenamentoObjetos;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ErrosPassageiros;
import pt.uminho.mapq.comum.Mensagens.EnvioRegistado;
import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.RegraEmFalha;
import pt.uminho.mapq.comum.Mensagens.ValidacaoConcluida;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de validação ({P2}). Filter F3 Validar: {UC2.1.c} Motor de validação, que realiza os UC2.1 a UC2.5.
 *
 * Lê do tópico envios, encaminha cada envio para a rota do seu formato (DC3, content-based router) e, no fim,
 * grava os resultados (DC8) e publica validacaoConcluida no tópico validados. Dentro da rota GTFS, as cinco
 * verificações são filters em sequência; uma falha bloqueante de completude dispensa as restantes.
 *
 * Falhas (RNF19, DC6): se a validação de um envio rebentar por um motivo que não passa com o tempo (um ficheiro
 * que o validador não consegue tratar, um ficheiro que já não está no armazenamento), o envio é rejeitado com uma
 * falha bloqueante P01, como qualquer outra rejeição (RN05), e os envios seguintes continuam. Uma mensagem que nem
 * se consegue ler vai para o tópico rejeitados. Só as falhas passageiras (base de dados ou armazenamento em baixo)
 * fazem a mensagem voltar ao tópico, para ser tratada quando o serviço voltar (RNF05).
 */
public class RotasValidacao extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasValidacao.class);

    /** De onde a F3 lê e para onde escreve (TOPICO_F3_ENTRADA e TOPICO_F3_SAIDA; por omissão, envios e validados). */
    private final String entrada = Topicos.topico("F3_ENTRADA", Topicos.ENVIOS);
    private final String saida = Topicos.topico("F3_SAIDA", Topicos.VALIDADOS);
    private static final String FALHAS = "falhas";
    private static final String BLOQUEANTE = "bloqueante";
    private static final String DADOS = "dados";
    private static final String FEED = "feed";
    private static final String DESTINO = "topicoDestino";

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
        // as falhas são tratadas pelo doTry/doCatch da rota F3 (ver tratarFalha)
        errorHandler(noErrorHandler());

        from(Topicos.consumir(entrada, "mapq-validacao")).routeId("F3-validar")
                .setProperty("original", body())
                .doTry()
                    .unmarshal().json(JsonLibrary.Jackson, EnvioRegistado.class)
                    .process(this::preparar)
                    .log("A validar o envio ${exchangeProperty.idEnvio} (${exchangeProperty.formato})")
                    .to("direct:rota-do-formato")
                    .process(this::verificarLicenca)
                    .process(this::concluir)
                .doCatch(Exception.class)
                    .process(this::tratarFalha)
                .end()
                .process(Topicos::prepararEnvio)
                .marshal().json()
                .toD("kafka:${exchangeProperty." + DESTINO + "}?brokers={{kafka.brokers}}&requestRequiredAcks=all")
                .log("${exchangeProperty.resumo}");

        // DC3: uma rota por formato (content-based router)
        from("direct:rota-do-formato").routeId("F3-rota-do-formato")
                .choice()
                    .when(exchangeProperty("formato").isEqualTo("GTFS")).to("direct:rota-gtfs")
                    .when(exchangeProperty("formato").isEqualTo("GEOJSON")).to("direct:rota-geojson")
                    .when(exchangeProperty("formato").isEqualTo("CSV")).to("direct:rota-csv")
                    .when(exchangeProperty("formato").isEqualTo("KML")).to("direct:rota-kml")
                    .otherwise().throwException(new IllegalArgumentException("Formato sem rota de validação"))
                .end();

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

        // as outras rotas fazem as mesmas cinco verificações (UC2.1 a UC2.5), com as regras do standard de cada formato
        from("direct:rota-geojson").routeId("rota-geojson")
                .process(e -> acrescentar(e, ValidadorGeoJson.validar(e.getProperty(DADOS, byte[].class),
                        e.getProperty("regras", RegrasQualidade.class), LocalDate.now(relogio))));
        from("direct:rota-csv").routeId("rota-csv")
                .process(e -> acrescentar(e, ValidadorCsv.validar(e.getProperty(DADOS, byte[].class),
                        e.getProperty("regras", RegrasQualidade.class), LocalDate.now(relogio))));
        from("direct:rota-kml").routeId("rota-kml")
                .process(e -> acrescentar(e, ValidadorKml.validar(e.getProperty(DADOS, byte[].class),
                        e.getProperty("regras", RegrasQualidade.class), LocalDate.now(relogio))));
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
        } catch (FeedGtfs.DemasiadoGrande ex) {
            acrescentar(e, List.of(Falha.bloqueante(Dimensao.CONFORMIDADE, "P02", "",
                    "O ficheiro é demasiado grande para ser validado: " + ex.getMessage())));
        } catch (IOException ex) {
            acrescentar(e, List.of(Falha.bloqueante(Dimensao.COMPLETUDE, "C01", "",
                    "O ficheiro não se consegue ler como ZIP: " + ex.getMessage())));
        } catch (OutOfMemoryError ex) {
            e.removeProperty(FEED);
            acrescentar(e, List.of(Falha.bloqueante(Dimensao.CONFORMIDADE, "P02", "",
                    "O ficheiro é demasiado grande para a memória do nó de validação")));
        }
    }

    /** Um filter da rota GTFS: aplica uma verificação e acrescenta as falhas. */
    private Processor passo(VerificacaoGtfs verificacao) {
        return e -> {
            FeedGtfs feed = e.getProperty(FEED, FeedGtfs.class);
            if (feed != null) {
                try {
                    acrescentar(e, verificacao.verificar(feed, e.getProperty("regras", RegrasQualidade.class)));
                } catch (OutOfMemoryError ex) {
                    e.removeProperty(FEED);
                    throw new IllegalStateException("memória insuficiente na verificação de "
                            + verificacao.dimensao().casoDeUso());
                }
            }
        };
    }

    /** UC2.5, passo 2 e RN07: o dataset tem de ter uma licença definida nos metadados (Catálogo de datasets). */
    private void verificarLicenca(Exchange e) throws Exception {
        EnvioRegistado envio = e.getProperty("envio", EnvioRegistado.class);
        if (bd.licencaDoDataset(envio.dataset()).isEmpty()) {
            acrescentar(e, List.of(Falha.importante(Dimensao.CONFORMIDADE, "F06", "", 0,
                    "O dataset " + envio.dataset() + " não tem licença definida nos metadados (RN07)")));
        }
    }

    @SuppressWarnings("unchecked")
    private static void acrescentar(Exchange e, List<Falha> todas) {
        // UC11.4: as regras que o gestor desligou deixam de ser verificadas (as obrigatórias nunca se desligam)
        RegrasQualidade regras = e.getProperty("regras", RegrasQualidade.class);
        List<Falha> novas = regras == null ? todas : regras.soLigadas(todas);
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
        e.setProperty("resumo", "Validação concluída: " + envio.id() + " com " + falhas.size() + " falhas"
                + (bloqueante ? " (bloqueante)" : ""));
        e.setProperty(DESTINO, saida);
        e.getIn().setBody(ValidacaoConcluida.de(envio, regras.versao(), falhas.size(), bloqueante,
                regrasEmFalha(falhas)));
    }

    /**
     * As falhas agrupadas por regra, pela ordem em que aparecem: o que a F4 precisa para classificar, sem ir à base
     * de dados (a pontuação conta regras e não ocorrências).
     */
    static List<RegraEmFalha> regrasEmFalha(List<Falha> falhas) {
        Map<String, RegraEmFalha> porRegra = new LinkedHashMap<>();
        for (Falha f : falhas) {
            porRegra.merge(f.regra(), new RegraEmFalha(f.regra(), f.dimensao().name(), f.gravidade().name(), 1,
                    f.mensagem()), (a, b) -> new RegraEmFalha(a.regra(), a.dimensao(), a.gravidade(),
                    a.ocorrencias() + 1, a.exemplo()));
        }
        return new ArrayList<>(porRegra.values());
    }

    /**
     * Uma falha durante a validação. Se for passageira (base de dados ou armazenamento em baixo), a mensagem volta
     * ao tópico. Se não, é tratada de vez: o envio é rejeitado com a falha P01 ou, se a mensagem nem se consegue
     * ler, ela vai para o tópico rejeitados. Em ambos os casos a mensagem fica tratada e as seguintes avançam.
     */
    private void tratarFalha(Exchange e) throws Exception {
        Throwable causa = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
        String motivo = causa == null ? "erro desconhecido"
                : causa.getClass().getSimpleName() + (causa.getMessage() == null ? "" : ": " + causa.getMessage());
        if (ErrosPassageiros.passageira(causa)) {
            LOG.warn("Falha passageira ao validar ({}); a mensagem volta ao tópico {}", motivo, entrada);
            Thread.sleep(ErrosPassageiros.ESPERA_MS);
            throw causa instanceof Exception ex ? ex : new IllegalStateException(causa);
        }
        e.removeProperty(DADOS);
        e.removeProperty(FEED);
        EnvioRegistado envio = e.getProperty("envio", EnvioRegistado.class);
        if (envio == null) {
            LOG.warn("Mensagem ilegível no tópico {}, posta nos rejeitados: {}", entrada, motivo);
            e.setProperty(DESTINO, Topicos.rejeitados());
            e.setProperty("resumo", "Mensagem ilegível posta no tópico rejeitados");
            e.getIn().setBody(MensagemRejeitada.de(entrada, "F3 Validar", motivo,
                    e.getProperty("original", String.class)));
            return;
        }
        LOG.warn("Não foi possível validar o envio {}: {}. O envio é rejeitado (P01)", envio.id(), motivo);
        RegrasQualidade regras = e.getProperty("regras", RegrasQualidade.class);
        String versao = regras == null ? "—" : regras.versao();
        Falha p01 = Falha.bloqueante(Dimensao.CONFORMIDADE, "P01", "",
                "Não foi possível validar o ficheiro (" + motivo + "). Verifique o ficheiro e envie-o de novo.");
        bd.gravarResultados(envio.id(), versao, List.of(p01));
        e.setProperty(DESTINO, saida);
        e.setProperty("resumo", "Validação impossível: " + envio.id() + " segue como rejeitado (P01)");
        e.getIn().setBody(ValidacaoConcluida.de(envio, versao, 1, true, regrasEmFalha(List.of(p01))));
    }
}
