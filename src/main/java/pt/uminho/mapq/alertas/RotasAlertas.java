package pt.uminho.mapq.alertas;

import java.util.Optional;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.dataformat.JsonLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.Config;
import pt.uminho.mapq.comum.ErrosPassageiros;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.Problema;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de alertas ({P4}). Filters F6 Gerar alerta ({UC5.1.c} Gestor de alertas) e F7 Notificar
 * ({UC5.2.c} Notificador). Quem deteta uma falha só a publica no tópico falhas (DC6); o aviso é tratado aqui.
 *
 * Entre F6 e F7 a mensagem avisar(alerta) é assíncrona e fica dentro do nó de alertas, sem tópico, como no M2
 * (Tabela 33): uma fila em memória do Camel (seda). O tópico pedidos-de-email é de outro caso de uso (as
 * instruções de acesso dos utilizadores novos, UC12) e não é usado aqui. O email é simulado (escrito no registo
 * e na tabela avisos); o envio por SMTP ao servidor de email fica fora do M3.
 */
public class RotasAlertas extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasAlertas.class);

    /** Mensagem avisar(alerta) entre F6 e F7, dentro do nó. */
    public record Aviso(long alertaId, FalhaDeQualidade falha) {
    }

    private final BaseDados bd;

    public RotasAlertas(BaseDados bd) {
        this.bd = bd;
    }

    @Override
    public void configure() {
        // no F6 as falhas são tratadas pelo doTry/doCatch (ver tratarFalha)
        errorHandler(noErrorHandler());

        from(Topicos.consumir(Topicos.FALHAS, "mapq-alertas")).routeId("F6-gerar-alerta")
                .setProperty("original", body())
                .doTry()
                    .unmarshal().json(JsonLibrary.Jackson, FalhaDeQualidade.class)
                    .process(this::gerarAlerta)
                .doCatch(Exception.class)
                    .process(this::tratarFalha)
                .end()
                .choice()
                    .when(exchangeProperty("rejeitada").isEqualTo(true))
                        .process(Topicos::prepararEnvio)
                        .marshal().json()
                        .to(Topicos.produzir(Topicos.REJEITADOS))
                    .when(exchangeProperty("notificar").isEqualTo(true))
                        .to("seda:avisar")
                .end();

        // F7: se o aviso não puder ser registado (base de dados em baixo), repete com espera crescente até
        // conseguir, como o Notificador faz com o email (UC5.2, fluxo 2a; DC7)
        from("seda:avisar")
                .errorHandler(defaultErrorHandler().maximumRedeliveries(-1).redeliveryDelay(2000)
                        .useExponentialBackOff().maximumRedeliveryDelay(30000))
                .routeId("F7-notificar")
                .process(this::notificar);
    }

    /** UC5.1 Gerar alerta: novo alerta, ou mais uma ocorrência de um alerta aberto (fluxo 2a), sem novo aviso. */
    private void gerarAlerta(Exchange e) throws Exception {
        FalhaDeQualidade f = e.getIn().getBody(FalhaDeQualidade.class);
        Problema p = f.problemaOuDeduzido();
        // "o mesmo problema": o mesmo tipo e, numa rejeição, o mesmo motivo
        String chave = p == Problema.ENVIO_REJEITADO ? p.name() + ":" + f.motivo() : p.name();
        // {UC5.1.d} Registo de alertas
        Optional<Long> novo = bd.registarAlerta(f.id(), f.fonte(), f.dataset(), p.name(), p.gravidade(), chave,
                f.motivo());
        if (novo.isPresent()) {
            e.setProperty("notificar", true);
            e.getIn().setBody(new Aviso(novo.get(), f));
            LOG.info("Alerta {} criado ({}, envio {})", novo.get(), p, f.id());
        } else {
            LOG.info("Envio {}: {} já tem um alerta aberto (ou a mensagem é repetida); sem novo aviso", f.id(), p);
        }
    }

    /** UC5.2 Enviar notificação: email (simulado) com o resumo e a ligação para o relatório, e Caixa de avisos. */
    private void notificar(Exchange e) throws Exception {
        Aviso a = e.getIn().getBody(Aviso.class);
        FalhaDeQualidade f = a.falha();
        String destino = bd.contactoDaFonte(f.fonte()).orElse("publicador desconhecido");
        String inicio = switch (f.problemaOuDeduzido()) {
            case ENVIO_REJEITADO -> "O envio " + f.id() + " do dataset " + f.dataset()
                    + " foi rejeitado e não foi publicado; a versão anterior continua publicada. Motivo: ";
            case SELO_FRACO, SELO_DESATUALIZADO -> "O envio " + f.id() + " do dataset " + f.dataset()
                    + " foi publicado com avisos. ";
            case VALIDADE_A_EXPIRAR -> "Aviso preventivo sobre o dataset " + f.dataset() + ". ";
        };
        String texto = inicio + f.motivo() + " Relatório: " + Config.urlPublico() + "/api/envios/" + f.id();
        // {UC5.2.i.1} Serviço de email (simulado) e {UC5.2.i.2} Caixa de avisos
        bd.registarAviso(a.alertaId(), destino, "email", texto);
        bd.registarAviso(a.alertaId(), f.fonte(), "caixa-de-avisos", texto);
        LOG.info("Aviso enviado a {} (email simulado): {}", destino, texto);
    }

    private void tratarFalha(Exchange e) throws Exception {
        Throwable causa = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
        String motivo = causa == null ? "erro desconhecido"
                : causa.getClass().getSimpleName() + (causa.getMessage() == null ? "" : ": " + causa.getMessage());
        if (ErrosPassageiros.passageira(causa)) {
            LOG.warn("Falha passageira ao gerar o alerta ({}); a mensagem volta ao tópico falhas", motivo);
            Thread.sleep(ErrosPassageiros.ESPERA_MS);
            throw causa instanceof Exception ex ? ex : new IllegalStateException(causa);
        }
        LOG.warn("Mensagem do tópico falhas posta nos rejeitados: {}", motivo);
        e.setProperty("rejeitada", true);
        e.getIn().setBody(MensagemRejeitada.de(Topicos.FALHAS, "F6 Gerar alerta", motivo,
                e.getProperty("original", String.class)));
    }
}
