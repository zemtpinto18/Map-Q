package pt.uminho.mapq.alertas;

import java.util.Map;
import java.util.Optional;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.dataformat.JsonLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.Config;
import pt.uminho.mapq.comum.ErrosPassageiros;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.AlertaAberto;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.Problema;
import pt.uminho.mapq.comum.Mensagens.ResolucaoDeAlertas;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de alertas ({P4}). Filters F6 Gerar alerta ({UC5.1.c} Gestor de alertas) e F7 Notificar
 * ({UC5.2.c} Notificador). Quem deteta uma falha só a publica no tópico falhas (DC6); o aviso é tratado aqui.
 *
 * As duas rotas são filters autónomos e só comunicam por tópicos: a F6 lê o tópico falhas e, por cada alerta novo,
 * escreve uma mensagem alertaAberto no tópico avisos, que a F7 lê. No M2 (Tabela 33) esta passagem era uma fila em
 * memória dentro do nó; passou a tópico para a F7 não depender da F6 e para nenhum aviso se perder se o nó parar
 * entre o registo do alerta e o aviso. Só a F6 escreve no Registo de alertas, incluindo a resolução dos alertas, que
 * a F4 pede pela mensagem resolucaoDeAlertas; só a F7 escreve na Caixa de avisos. O email é simulado (escrito no
 * registo e na tabela avisos); o envio por SMTP ao servidor de email fica fora do M3.
 */
public class RotasAlertas extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasAlertas.class);

    /** De onde a F6 e a F7 leem e para onde a F6 escreve (TOPICO_F6_ENTRADA, TOPICO_F6_SAIDA, TOPICO_F7_ENTRADA). */
    private final String entradaF6 = Topicos.topico("F6_ENTRADA", Topicos.FALHAS);
    private final String saidaF6 = Topicos.topico("F6_SAIDA", Topicos.AVISOS);
    private final String entradaF7 = Topicos.topico("F7_ENTRADA", Topicos.AVISOS);

    private final BaseDados bd;

    public RotasAlertas(BaseDados bd) {
        this.bd = bd;
    }

    @Override
    public void configure() {
        // as falhas são tratadas pelo doTry/doCatch de cada rota (ver tratarFalha)
        errorHandler(noErrorHandler());

        from(Topicos.consumir(entradaF6, "mapq-alertas")).routeId("F6-gerar-alerta")
                .setProperty("original", body())
                .doTry()
                    .unmarshal().json(JsonLibrary.Jackson, Map.class)
                    .process(this::gerarAlerta)
                .doCatch(Exception.class)
                    .process(e -> tratarFalha(e, entradaF6, "F6 Gerar alerta"))
                .end()
                .filter(exchangeProperty("saida").isNotNull())
                    .setBody(exchangeProperty("saida"))
                    .process(Topicos::prepararEnvio)
                    .marshal().json()
                    .toD("kafka:${exchangeProperty.topicoDestino}?brokers={{kafka.brokers}}&requestRequiredAcks=all")
                .end();

        // F7: se o aviso não puder ser registado (base de dados em baixo), a mensagem não é dada como lida e volta
        // a ser tratada, como o Notificador faz com o email (UC5.2, fluxo 2a; DC7)
        from(Topicos.consumir(entradaF7, "mapq-notificacao")).routeId("F7-notificar")
                .setProperty("original", body())
                .doTry()
                    .unmarshal().json(JsonLibrary.Jackson, AlertaAberto.class)
                    .process(this::notificar)
                .doCatch(Exception.class)
                    .process(e -> tratarFalha(e, entradaF7, "F7 Notificar"))
                .end()
                .filter(exchangeProperty("saida").isNotNull())
                    .setBody(exchangeProperty("saida"))
                    .process(Topicos::prepararEnvio)
                    .marshal().json()
                    .to(Topicos.produzir(Topicos.rejeitados()))
                .end();
    }

    /**
     * UC5.1 Gerar alerta: novo alerta, ou mais uma ocorrência de um alerta aberto (fluxo 2a), sem novo aviso. Uma
     * mensagem resolucaoDeAlertas resolve os alertas que o envio deixou de ter (UC7.3).
     */
    @SuppressWarnings("unchecked")
    private void gerarAlerta(Exchange e) throws Exception {
        Map<String, Object> m = e.getIn().getBody(Map.class);
        if ("resolucaoDeAlertas".equals(m.get("tipo"))) {
            ResolucaoDeAlertas r = Json.MAPPER.convertValue(m, ResolucaoDeAlertas.class);
            int n = bd.resolverAlertas(r.dataset(), r.id(), r.tipos(), r.recebidoEm());
            LOG.info("F6 Gerar alerta - Envio {}: {} alerta(s) do dataset {} resolvido(s)", r.id(), n, r.dataset());
            return;
        }
        FalhaDeQualidade f = Json.MAPPER.convertValue(m, FalhaDeQualidade.class);
        Problema p = f.problemaOuDeduzido();
        // "o mesmo problema": o mesmo tipo e, numa rejeição, o mesmo motivo
        String chave = p == Problema.ENVIO_REJEITADO ? p.name() + ":" + f.motivo() : p.name();
        // {UC5.1.d} Registo de alertas
        Optional<Long> novo = bd.registarAlerta(f.id(), f.fonte(), f.dataset(), p.name(), p.gravidade(), chave,
                f.motivo(), f.recebidoEm());
        if (novo.isPresent()) {
            e.setProperty("topicoDestino", saidaF6);
            e.setProperty("saida", AlertaAberto.de(novo.get(), f));
            LOG.info("F6 Gerar alerta - Alerta {} criado ({}, envio {}); posto no tópico avisos", novo.get(), p, f.id());
        } else {
            LOG.info("F6 Gerar alerta - Envio {}: {} já tem um alerta aberto (ou a mensagem é repetida); sem novo aviso", f.id(), p);
        }
    }

    /**
     * UC5.2 Enviar notificação: email (simulado) com o resumo e a ligação para o relatório, e Caixa de avisos.
     * Idempotente: uma mensagem alertaAberto repetida não volta a avisar.
     */
    private void notificar(Exchange e) throws Exception {
        AlertaAberto a = e.getIn().getBody(AlertaAberto.class);
        String destino = bd.contactoDaFonte(a.fonte()).orElse("publicador desconhecido");
        String inicio = switch (a.problemaEnum()) {
            case ENVIO_REJEITADO -> "O envio " + a.id() + " do dataset " + a.dataset()
                    + " foi rejeitado e não foi publicado; a versão anterior continua publicada. Motivo: ";
            case SELO_FRACO, SELO_DESATUALIZADO -> "O envio " + a.id() + " do dataset " + a.dataset()
                    + " foi publicado com avisos. ";
            case VALIDADE_A_EXPIRAR -> "Aviso preventivo sobre o dataset " + a.dataset() + ". ";
            case PUBLICACAO_CANCELADA -> "O envio " + a.id() + " do dataset " + a.dataset()
                    + " não foi publicado. ";
        };
        String texto = inicio + a.motivo() + " Relatório: " + Config.urlPublico() + "/api/envios/" + a.id();
        // {UC5.2.i.1} Serviço de email (simulado) e {UC5.2.i.2} Caixa de avisos
        if (bd.registarAvisos(a.alertaId(), destino, a.fonte(), texto)) {
            LOG.info("F7 Notificar - Envio {}: aviso do alerta {} enviado a {} (email simulado): {}", a.id(), a.alertaId(), destino,
                    texto);
        } else {
            LOG.info("F7 Notificar - Envio {}: o alerta {} já tinha sido avisado (mensagem repetida)", a.id(), a.alertaId());
        }
    }

    private void tratarFalha(Exchange e, String topico, String filter) throws Exception {
        Throwable causa = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
        String motivo = causa == null ? "erro desconhecido"
                : causa.getClass().getSimpleName() + (causa.getMessage() == null ? "" : ": " + causa.getMessage());
        if (ErrosPassageiros.passageira(causa)) {
            LOG.warn("Falha passageira em {} ({}); a mensagem volta ao tópico {}", filter, motivo, topico);
            Thread.sleep(ErrosPassageiros.ESPERA_MS);
            throw causa instanceof Exception ex ? ex : new IllegalStateException(causa);
        }
        LOG.warn("Mensagem do tópico {} posta nos rejeitados: {}", topico, motivo);
        e.setProperty("topicoDestino", Topicos.rejeitados());
        e.setProperty("saida", MensagemRejeitada.de(topico, filter, motivo, e.getProperty("original", String.class)));
    }
}
