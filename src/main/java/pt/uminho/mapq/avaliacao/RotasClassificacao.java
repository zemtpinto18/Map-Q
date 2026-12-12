package pt.uminho.mapq.avaliacao;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.dataformat.JsonLibrary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Selo;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.ClienteEstadoEnvio.TransicaoInvalida;
import pt.uminho.mapq.comum.ErrosPassageiros;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Mensagens.Mensagem;
import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
import pt.uminho.mapq.comum.Mensagens.ValidacaoConcluida;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de validação ({P2}). Filter F4 Classificar: {UC2.6.1.c} Classificador de qualidade (UC2.6.1).
 *
 * Diagrama S2 do M2: calcula a pontuação e o selo (RN01 a RN05, RN11), guarda-os, pede a mudança de estado ao
 * Gestor do estado do envio e entrega o resultado: prontoAPublicar no tópico prontos-a-publicar e, quando há
 * alguma coisa a avisar, falhaDeQualidade no tópico falhas (ponto de extensão "Falha de validação", UC5.0, e o
 * aviso preventivo da RN10).
 */
public class RotasClassificacao extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasClassificacao.class);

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
        errorHandler(noErrorHandler());

        from(Topicos.consumir(Topicos.VALIDADOS, "mapq-classificacao")).routeId("F4-classificar")
                .setProperty("original", body())
                .doTry()
                    .unmarshal().json(JsonLibrary.Jackson, ValidacaoConcluida.class)
                    .process(this::classificar)
                .doCatch(Exception.class)
                    .process(this::tratarFalha)
                .end()
                .log("${exchangeProperty.resumo}")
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
        e.setProperty("idEnvio", v.id());
        // as mesmas regras com que o envio foi validado (RNF06)
        RegrasQualidade regras = bd.regras(v.versaoRegras());
        List<Falha> falhas = bd.falhasDoEnvio(v.id());
        Classificacao cl = classificador.classificar(falhas, regras,
                bd.intervalosAteEnvio(v.id(), regras.intervalosRegularidade()));
        bd.gravarClassificacao(v.id(), regras.versao(), cl);

        List<Saida> saidas = new ArrayList<>();
        if (cl.bloqueante()) {
            // RN05: com uma falha bloqueante, o envio é rejeitado e não é publicado; a versão anterior mantém-se
            String motivo = falhas.stream().filter(f -> f.gravidade() == Gravidade.BLOQUEANTE)
                    .map(Falha::mensagem).distinct().limit(3).collect(Collectors.joining("; "));
            estado.mudar(v.id(), EstadoEnvio.REJEITADO, motivo);
            saidas.add(new Saida(Topicos.FALHAS, FalhaDeQualidade.rejeitado(v, motivo)));
            e.setProperty("resumo", "Envio " + v.id() + ": rejeitado (" + motivo + ")");
        } else {
            // {UC1.1.d} Catálogo de datasets: selo e pontuação atuais (UC2.6.1, passo 6)
            bd.atualizarCatalogo(v.dataset(), v.id(), cl);
            // UC7.3: este envio resolve os alertas abertos do dataset que já não se verificam
            bd.resolverAlertas(v.dataset(), v.id(), !cl.selo().exigeAviso(), falhas.stream().noneMatch(f ->
                    ClassificadorQualidade.REGRA_EXPIRADO.equals(f.regra())
                            || ClassificadorQualidade.REGRA_A_EXPIRAR.equals(f.regra())));
            estado.mudar(v.id(), EstadoEnvio.PRONTO_A_PUBLICAR, "selo " + cl.selo().descricao()
                    + (cl.indicacaoNap() ? ", indicado para o NAP" : ", sem indicação para o NAP"));
            // RN06: publicado em todos os casos; indicação NAP só com selo Bom ou Aceitável
            saidas.add(new Saida(Topicos.PRONTOS_A_PUBLICAR,
                    ProntoAPublicar.de(v, cl.pontuacao(), cl.selo().descricao(), cl.indicacaoNap())));
            if (cl.selo().exigeAviso()) {
                // UC2.6.1, fluxo 5a: selo Fraco ou Desatualizado aciona o UC5.0
                saidas.add(new Saida(Topicos.FALHAS, FalhaDeQualidade.seloComAviso(v, cl.selo().descricao(),
                        cl.selo() == Selo.DESATUALIZADO, cl.pontuacao())));
            }
            falhas.stream().filter(f -> ClassificadorQualidade.REGRA_A_EXPIRAR.equals(f.regra())).findFirst()
                    .ifPresent(f -> saidas.add(new Saida(Topicos.FALHAS, FalhaDeQualidade.validadeAExpirar(v,
                            f.mensagem() + ".")))); // RN10: aviso preventivo ao publicador
            e.setProperty("resumo", "Envio " + v.id() + ": selo " + cl.selo().descricao() + ", pontuação "
                    + cl.pontuacao() + (cl.indicacaoNap() ? ", indicado para o NAP" : ""));
        }
        e.setProperty("saidas", saidas);
    }

    /**
     * Uma falha ao classificar. Passageira (base de dados ou Gestor do estado em baixo): a mensagem volta ao
     * tópico. Mensagem repetida de um envio que já seguiu em frente (o Gestor recusa a transição): ignorada.
     * Mensagem ilegível ou outro erro permanente: vai para o tópico rejeitados, com o motivo.
     */
    private void tratarFalha(Exchange e) throws Exception {
        Throwable causa = e.getProperty(Exchange.EXCEPTION_CAUGHT, Throwable.class);
        String motivo = causa == null ? "erro desconhecido"
                : causa.getClass().getSimpleName() + (causa.getMessage() == null ? "" : ": " + causa.getMessage());
        List<Saida> saidas = new ArrayList<>();
        if (ErrosPassageiros.passageira(causa)) {
            LOG.warn("Falha passageira ao classificar ({}); a mensagem volta ao tópico validados", motivo);
            Thread.sleep(ErrosPassageiros.ESPERA_MS);
            throw causa instanceof Exception ex ? ex : new IllegalStateException(causa);
        } else if (causa instanceof TransicaoInvalida) {
            e.setProperty("resumo", "Classificação ignorada (envio " + e.getProperty("idEnvio") + " já tratado): "
                    + motivo);
        } else {
            LOG.warn("Mensagem do tópico validados posta nos rejeitados: {}", motivo);
            saidas.add(new Saida(Topicos.REJEITADOS, MensagemRejeitada.de(Topicos.VALIDADOS, "F4 Classificar",
                    motivo, e.getProperty("original", String.class))));
            e.setProperty("resumo", "Mensagem posta no tópico rejeitados: " + motivo);
        }
        e.setProperty("saidas", saidas);
    }
}
