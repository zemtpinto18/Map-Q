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
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.comum.BaseDados;
import pt.uminho.mapq.comum.ClienteEstadoEnvio;
import pt.uminho.mapq.comum.ClienteEstadoEnvio.TransicaoInvalida;
import pt.uminho.mapq.comum.ErrosPassageiros;
import pt.uminho.mapq.comum.EstadoEnvio;
import pt.uminho.mapq.comum.Mensagens.FalhaDeQualidade;
import pt.uminho.mapq.comum.Mensagens.Mensagem;
import pt.uminho.mapq.comum.Mensagens.MensagemRejeitada;
import pt.uminho.mapq.comum.Mensagens.Problema;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;
import pt.uminho.mapq.comum.Mensagens.RegraEmFalha;
import pt.uminho.mapq.comum.Mensagens.ResolucaoDeAlertas;
import pt.uminho.mapq.comum.Mensagens.ValidacaoConcluida;
import pt.uminho.mapq.comum.Topicos;

/**
 * Nó de validação ({P2}). Filter F4 Classificar: {UC2.6.1.c} Classificador de qualidade (UC2.6.1).
 *
 * Diagrama S2 do M2: calcula a pontuação e o selo (RN01 a RN05, RN11), guarda-os, pede a mudança de estado ao
 * Gestor do estado do envio e entrega o resultado: prontoAPublicar no tópico prontos-a-publicar e, quando há
 * alguma coisa a avisar, falhaDeQualidade no tópico falhas (ponto de extensão "Falha de validação", UC5.0, e o
 * aviso preventivo da RN10). Quando o envio deixa de ter um problema, resolucaoDeAlertas no tópico falhas, para a F6
 * resolver os alertas (UC7.3). Tudo o que a F4 precisa chega na mensagem validacaoConcluida.
 */
public class RotasClassificacao extends RouteBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(RotasClassificacao.class);

    /** Uma mensagem a entregar e o tópico de destino. */
    public record Saida(String topico, Mensagem mensagem) {
    }

    /**
     * De onde a F4 lê e para onde escreve (TOPICO_F4_ENTRADA, TOPICO_F4_SAIDA e TOPICO_F4_FALHAS; por omissão,
     * validados, prontos-a-publicar e falhas).
     */
    private final String entrada = Topicos.topico("F4_ENTRADA", Topicos.VALIDADOS);
    private final String saida = Topicos.topico("F4_SAIDA", Topicos.PRONTOS_A_PUBLICAR);
    private final String falhasTopico = Topicos.topico("F4_FALHAS", Topicos.FALHAS);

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

        from(Topicos.consumir(entrada, "mapq-classificacao")).routeId("F4-classificar")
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
        if (v.regrasEmFalha() == null || v.intervalos() == null) {
            // esquema 1, anterior a este: não traz as falhas e a F4 não as vai buscar à base de dados
            throw new IllegalArgumentException("validacaoConcluida versão " + v.versao()
                    + " sem as regras em falha; o envio tem de ser enviado de novo");
        }
        RegrasQualidade regras = bd.regras(v.versaoRegras());
        // as falhas e os intervalos chegam na mensagem: a F4 não lê o que a F3 ou a F1 escreveram na base de dados
        List<Falha> falhas = falhas(v.regrasEmFalha());
        List<Integer> intervalos = v.intervalos().subList(0,
                Math.min(regras.intervalosRegularidade(), v.intervalos().size()));
        Classificacao cl = classificador.classificar(falhas, regras, intervalos);
        bd.gravarClassificacao(v.id(), regras.versao(), cl);

        List<Saida> saidas = new ArrayList<>();
        if (cl.bloqueante()) {
            // RN05: com uma falha bloqueante, o envio é rejeitado e não é publicado; a versão anterior mantém-se
            String motivo = falhas.stream().filter(f -> f.gravidade() == Gravidade.BLOQUEANTE)
                    .map(Falha::mensagem).distinct().limit(3).collect(Collectors.joining("; "));
            estado.mudar(v.id(), EstadoEnvio.REJEITADO, motivo);
            saidas.add(new Saida(falhasTopico, FalhaDeQualidade.rejeitado(v, motivo)));
            e.setProperty("resumo", "Envio " + v.id() + ": rejeitado (" + motivo + ")");
        } else {
            // {UC1.1.d} Catálogo de datasets: selo e pontuação atuais (UC2.6.1, passo 6)
            bd.atualizarCatalogo(v.dataset(), v.id(), cl);
            // UC7.3: este envio resolve os alertas abertos do dataset que já não se verificam. Quem escreve no
            // Registo de alertas é só a F6: a F4 diz-lho por uma mensagem no tópico falhas
            List<String> resolvidos = new ArrayList<>();
            if (!cl.selo().exigeAviso()) {
                resolvidos.addAll(List.of(Problema.ENVIO_REJEITADO.name(), Problema.SELO_FRACO.name(),
                        Problema.SELO_DESATUALIZADO.name()));
            }
            if (falhas.stream().noneMatch(f -> ClassificadorQualidade.REGRA_EXPIRADO.equals(f.regra())
                    || ClassificadorQualidade.REGRA_A_EXPIRAR.equals(f.regra()))) {
                resolvidos.add(Problema.VALIDADE_A_EXPIRAR.name());
            }
            estado.mudar(v.id(), EstadoEnvio.PRONTO_A_PUBLICAR, "selo " + cl.selo().descricao()
                    + (cl.indicacaoNap() ? ", indicado para o NAP" : ", sem indicação para o NAP"));
            // RN06: publicado em todos os casos; indicação NAP só com selo Bom ou Aceitável
            saidas.add(new Saida(saida,
                    ProntoAPublicar.de(v, cl.pontuacao(), cl.selo().descricao(), cl.indicacaoNap())));
            if (!resolvidos.isEmpty()) {
                saidas.add(new Saida(falhasTopico, ResolucaoDeAlertas.de(v, resolvidos)));
            }
            if (cl.selo().exigeAviso()) {
                // UC2.6.1, fluxo 5a: selo Fraco ou Desatualizado aciona o UC5.0
                saidas.add(new Saida(falhasTopico, FalhaDeQualidade.seloComAviso(v, cl.selo().descricao(),
                        cl.selo() == Selo.DESATUALIZADO, cl.pontuacao())));
            }
            falhas.stream().filter(f -> ClassificadorQualidade.REGRA_A_EXPIRAR.equals(f.regra())).findFirst()
                    .ifPresent(f -> saidas.add(new Saida(falhasTopico, FalhaDeQualidade.validadeAExpirar(v,
                            f.mensagem() + ".")))); // RN10: aviso preventivo ao publicador
            e.setProperty("resumo", "Envio " + v.id() + ": selo " + cl.selo().descricao() + ", pontuação "
                    + cl.pontuacao() + (cl.indicacaoNap() ? ", indicado para o NAP" : ""));
        }
        e.setProperty("saidas", saidas);
    }

    /** As regras em falha da mensagem, uma falha por regra (a pontuação conta regras, não ocorrências). */
    static List<Falha> falhas(List<RegraEmFalha> regras) {
        List<Falha> l = new ArrayList<>();
        for (RegraEmFalha r : regras) {
            l.add(new Falha(Dimensao.valueOf(r.dimensao()), r.regra(), Gravidade.valueOf(r.gravidade()), "", 0,
                    r.exemplo()));
        }
        return l;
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
            LOG.warn("Falha passageira ao classificar ({}); a mensagem volta ao tópico {}", motivo, entrada);
            Thread.sleep(ErrosPassageiros.ESPERA_MS);
            throw causa instanceof Exception ex ? ex : new IllegalStateException(causa);
        } else if (causa instanceof TransicaoInvalida) {
            e.setProperty("resumo", "Classificação ignorada (envio " + e.getProperty("idEnvio") + " já tratado): "
                    + motivo);
        } else {
            LOG.warn("Mensagem do tópico {} posta nos rejeitados: {}", entrada, motivo);
            saidas.add(new Saida(Topicos.rejeitados(), MensagemRejeitada.de(entrada, "F4 Classificar",
                    motivo, e.getProperty("original", String.class))));
            e.setProperty("resumo", "Mensagem posta no tópico rejeitados: " + motivo);
        }
        e.setProperty("saidas", saidas);
    }
}
