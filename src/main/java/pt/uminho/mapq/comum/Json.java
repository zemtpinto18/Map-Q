package pt.uminho.mapq.comum;

import java.util.Map;

import org.apache.camel.Exchange;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Respostas JSON das APIs HTTP. */
public final class Json {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    private Json() {
    }

    public static String texto(Object o) {
        try {
            return MAPPER.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void responder(Exchange e, int codigo, Object corpo) {
        e.getMessage().removeHeaders("*");
        e.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, codigo);
        e.getMessage().setHeader(Exchange.CONTENT_TYPE, "application/json; charset=utf-8");
        e.getMessage().setBody(texto(corpo));
    }

    public static Map<String, Object> erro(String mensagem) {
        return Map.of("erro", mensagem);
    }
}
