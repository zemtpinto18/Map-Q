package pt.uminho.mapq.comum;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.file.NoSuchFileException;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.JsonParseException;

/** Que falhas fazem a mensagem voltar ao tópico (passageiras) e quais são tratadas de vez (permanentes). */
class ErrosPassageirosTest {

    @Test
    void servicosEmBaixoSaoPassageiros() {
        assertTrue(ErrosPassageiros.passageira(new SQLException("sem ligação", "08001")));
        assertTrue(ErrosPassageiros.passageira(new ConnectException("Connection refused")));
        assertTrue(ErrosPassageiros.passageira(new IOException("HTTP 500")));
        assertTrue(ErrosPassageiros.passageira(new RuntimeException(new SQLException("x", "57P01"))));
    }

    @Test
    void errosQueSeRepetiriamSaoPermanentes() {
        assertFalse(ErrosPassageiros.passageira(new SQLException("violação", "23505")));
        assertFalse(ErrosPassageiros.passageira(new SQLException("DC8", "P0001")));
        assertFalse(ErrosPassageiros.passageira(new NoSuchFileException("envios/x/a.zip")));
        assertFalse(ErrosPassageiros.passageira(new JsonParseException(null, "não é JSON")));
        assertFalse(ErrosPassageiros.passageira(new IllegalStateException("erro num validador")));
        assertFalse(ErrosPassageiros.passageira(null));
    }
}
