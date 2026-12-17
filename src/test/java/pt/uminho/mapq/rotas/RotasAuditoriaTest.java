package pt.uminho.mapq.rotas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static pt.uminho.mapq.rotas.RotasFiltrosTest.ILEGIVEL;
import static pt.uminho.mapq.rotas.RotasFiltrosTest.validacao;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import pt.uminho.mapq.auditoria.RotasAuditoria;
import pt.uminho.mapq.comum.Json;
import pt.uminho.mapq.comum.Mensagens.ProntoAPublicar;

/** Testes do filter F8 Auditar, acrescentado no teste de recombinação (guião do M3). */
class RotasAuditoriaTest {

    @Test
    void f8PassaAMensagemSemAMudar() throws Exception {
        try (Bancada b = new Bancada(new RotasAuditoria(), "F8-auditar", null, List.of(), null)) {
            ProntoAPublicar p = ProntoAPublicar.de(validacao(false, List.of()), 89, "Aceitável", true);
            b.enviar(Json.texto(p));
            assertEquals(Json.MAPPER.convertValue(p, Map.class), b.para("prontos-a-publicar").get(0).corpo());
        }
    }

    @Test
    void f8PoeUmaMensagemIlegivelNosRejeitados() throws Exception {
        try (Bancada b = new Bancada(new RotasAuditoria(), "F8-auditar", null, List.of(), null)) {
            b.enviar(ILEGIVEL);
            assertEquals("F8 Auditar", b.para("rejeitados").get(0).corpo().get("filter"));
            assertFalse(b.saidas.isEmpty());
        }
    }
}
