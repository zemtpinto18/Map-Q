package pt.uminho.mapq.alertas;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.apache.camel.model.dataformat.JsonLibrary;

import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de alertas ({P4}). Filters F6 Gerar alerta ({UC5.1.c} Gestor de alertas) e F7 Notificar
 * ({UC5.2.c} Notificador). Quem deteta uma falha só a publica no tópico falhas (DC6); o aviso é tratado aqui.
 *
 * Entre F6 e F7 a mensagem é assíncrona mas fica dentro do nó, sem tópico (M2, Tabela 31): usa-se uma fila
 * SEDA em memória. O email é simulado (escrito no registo e na tabela avisos); o envio por SMTP fica fora do M3.
 */
public class RotasAlertas extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasAlertas.class);

    /** Mensagem avisar(alerta) entre F6 e F7. */
    public record Aviso(long alertaId, FalhaDeQualidade falha) {
    }

    private final BaseDados bd;

    public RotasAlertas(BaseDados bd) {
        this.bd = bd;
    }

    @Override
    public void configure() {
        from(Topicos.consumir(Topicos.FALHAS, "mapq-alertas")).routeId("F6-gerar-alerta")
                .unmarshal().json(JsonLibrary.Jackson, FalhaDeQualidade.class)
                .process(this::gerarAlerta)
                .to("seda:avisar");

        from("seda:avisar").routeId("F7-notificar")
                .process(this::notificar);
    }

    private void gerarAlerta(Exchange e) throws Exception {
        FalhaDeQualidade f = e.getIn().getBody(FalhaDeQualidade.class);
        // {UC5.1.d} Registo de alertas
        long id = bd.registarAlerta(f.id(), f.fonte(), f.dataset(), f.bloqueante(), f.motivo());
        e.getIn().setBody(new Aviso(id, f));
    }

    private void notificar(Exchange e) throws Exception {
        Aviso a = e.getIn().getBody(Aviso.class);
        FalhaDeQualidade f = a.falha();
        String destino = bd.contactoDaFonte(f.fonte()).orElse("publicador desconhecido");
        String texto = (f.bloqueante()
                ? "O envio " + f.id() + " do dataset " + f.dataset() + " foi rejeitado e não foi publicado. Motivo: "
                : "O envio " + f.id() + " do dataset " + f.dataset() + " foi publicado com avisos. ")
                + f.motivo() + " Relatório: /api/envios/" + f.id();
        // {UC5.2.i.1} Serviço de email (simulado) e {UC5.2.i.2} Caixa de avisos
        bd.registarAviso(a.alertaId(), destino, "email", texto);
        bd.registarAviso(a.alertaId(), f.fonte(), "caixa-de-avisos", texto);
        LOG.info("Aviso enviado a {} (email simulado): {}", destino, texto);
    }
}
