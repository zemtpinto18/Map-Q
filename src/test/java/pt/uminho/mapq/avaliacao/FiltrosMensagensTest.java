package pt.uminho.mapq.avaliacao;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.comum.Formato;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.EnvioRegistado;
import pt.uminho.mapq.comum.Mensagens.RegraEmFalha;
import pt.uminho.mapq.comum.Mensagens.ValidacaoConcluida;

/**
 * A F4 classifica só com o que vem na mensagem validacaoConcluida (os filters só comunicam por tópicos): as falhas
 * agrupadas por regra dão a mesma pontuação e o mesmo selo que a lista completa de ocorrências.
 */
class FiltrosMensagensTest {

    private static final List<Falha> OCORRENCIAS = List.of(
            Falha.importante(Dimensao.VALORES, "V07", "stop_times.txt", 13973, "Velocidade impossível na viagem 501_1"),
            Falha.importante(Dimensao.VALORES, "V07", "stop_times.txt", 14593, "Velocidade impossível na viagem 501_1b"),
            Falha.aviso(Dimensao.CONSISTENCIA, "K09", "stops.txt", 0, "114 paragens sem viagens"),
            Falha.aviso(Dimensao.CONFORMIDADE, "F03", "feed_info.txt", 0, "Falta o feed_info.txt"));

    @Test
    void agrupaAsFalhasPorRegraComAsOcorrencias() {
        List<RegraEmFalha> r = RotasValidacao.regrasEmFalha(OCORRENCIAS);
        assertEquals(3, r.size());
        assertEquals("V07", r.get(0).regra());
        assertEquals(2, r.get(0).ocorrencias());
        assertEquals("IMPORTANTE", r.get(0).gravidade());
        assertEquals("Velocidade impossível na viagem 501_1", r.get(0).exemplo());
    }

    @Test
    void aMensagemDaAMesmaClassificacaoQueAsOcorrencias() {
        ClassificadorQualidade c = new ClassificadorQualidade();
        RegrasQualidade regras = RegrasQualidade.porOmissao();
        Classificacao direta = c.classificar(OCORRENCIAS, regras, List.of(10, 12));
        Classificacao pelaMensagem = c.classificar(
                RotasClassificacao.falhas(RotasValidacao.regrasEmFalha(OCORRENCIAS)), regras, List.of(10, 12));
        assertEquals(direta.selo(), pelaMensagem.selo());
        assertEquals(direta.pontuacao(), pelaMensagem.pontuacao());
    }

    @Test
    void aMensagemSobreviveAoJson() throws Exception {
        EnvioRegistado e = EnvioRegistado.de("e1", "cm-braga", "braga-rede-tp", Formato.GTFS, "envios/e1", "tub.zip",
                List.of(30, 29));
        ValidacaoConcluida v = ValidacaoConcluida.de(e, "2026.3", OCORRENCIAS.size(), false,
                RotasValidacao.regrasEmFalha(OCORRENCIAS));
        ValidacaoConcluida lida = Json.MAPPER.readValue(Json.texto(v), ValidacaoConcluida.class);
        assertEquals(v, lida);
        assertEquals(2, lida.versao());
        assertEquals(List.of(30, 29), lida.intervalos());
    }
}
