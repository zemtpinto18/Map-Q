package pt.uminho.mapq.avaliacao;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.dataformat.JsonLibrary;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Mensagens.Mensagem;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
import pt.uminho.mapq.comum.Mensagens.ValidacaoConcluida;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de validação ({P2}). Filter F4 Classificar: {UC2.6.1.c} Classificador de qualidade.
 *
 * Diagrama S2 do M2: calcula a pontuação e o selo, guarda-os, pede a mudança de estado ao Gestor do estado do
 * envio e entrega o resultado: prontoAPublicar no tópico prontos-a-publicar ou falhaDeQualidade no tópico falhas.
 */
public class RotasClassificacao extends RouteBuilder {

    /** Uma mensagem a entregar e o tópico de destino. */
    public record Saida(String topico, Mensagem mensagem) {
    }

    private final BaseDados bd;
    private final ClienteEstadoEnvio estado;
    private final ClassificadorQualidade classificador = new ClassificadorQualidade();

    public RotasClassificacao(BaseDados bd, ClienteEstadoEnvio estado) {
        this.bd = bd;
        this.estado = estado;
    }

    @Override
    public void configure() {
        from(Topicos.consumir(Topicos.VALIDADOS, "mapq-classificacao")).routeId("F4-classificar")
                .unmarshal().json(JsonLibrary.Jackson, ValidacaoConcluida.class)
                .process(this::classificar)
                .log("Envio ${exchangeProperty.idEnvio}: ${exchangeProperty.resumo}")
                .split(exchangeProperty("saidas"))
                    .process(e -> {
                        Saida s = e.getIn().getBody(Saida.class);
                        e.setProperty("topicoDestino", s.topico());
                        e.getIn().setBody(s.mensagem());
                    })
                    .process(Topicos::prepararEnvio)
                    .marshal().json()
                    .toD("kafka:${exchangeProperty.topicoDestino}?brokers={{kafka.brokers}}&requestRequiredAcks=all")
                .end();
    }

    private void classificar(Exchange e) throws Exception {
        ValidacaoConcluida v = e.getIn().getBody(ValidacaoConcluida.class);
        RegrasQualidade regras = bd.regrasAtivas();
        List<Falha> falhas = bd.falhasDoEnvio(v.id());
        Classificacao cl = classificador.classificar(falhas, regras);
        bd.gravarClassificacao(v.id(), regras.versao(), cl);

        List<Saida> saidas = new ArrayList<>();
        if (cl.bloqueante()) {
            // RN05: com uma falha bloqueante, o envio é rejeitado e não é publicado
            String motivo = falhas.stream().filter(f -> f.gravidade() == Gravidade.BLOQUEANTE)
                    .map(Falha::mensagem).distinct().limit(3).collect(Collectors.joining("; "));
            estado.mudar(v.id(), EstadoEnvio.REJEITADO, motivo);
            saidas.add(new Saida(Topicos.FALHAS, FalhaDeQualidade.bloqueante(v, motivo)));
            e.setProperty("resumo", "rejeitado (" + motivo + ")");
        } else {
            // {UC1.1.d} Catálogo de datasets: selo e pontuação atuais
            bd.atualizarCatalogo(v.dataset(), v.id(), cl);
            estado.mudar(v.id(), EstadoEnvio.PRONTO_A_PUBLICAR, "selo " + cl.selo().descricao());
            // indicação NAP: dados conformes com o standard podem seguir para o National Access Point
            boolean nap = cl.porDimensao().getOrDefault(Dimensao.CONFORMIDADE, 0) == 100;
            saidas.add(new Saida(Topicos.PRONTOS_A_PUBLICAR,
                    ProntoAPublicar.de(v, cl.pontuacao(), cl.selo().descricao(), nap)));
            if (cl.selo().exigeAviso()) {
                // RN06: publica, mas avisa o publicador
                saidas.add(new Saida(Topicos.FALHAS, FalhaDeQualidade.seloComAviso(v, cl.selo().descricao(), cl.pontuacao())));
            }
            e.setProperty("resumo", "selo " + cl.selo().descricao() + ", pontuação " + cl.pontuacao());
        }
        e.setProperty("idEnvio", v.id());
        e.setProperty("saidas", saidas);
    }
}
