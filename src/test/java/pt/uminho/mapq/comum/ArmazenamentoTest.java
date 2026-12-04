package pt.uminho.mapq.comum;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

class ArmazenamentoTest {

    /** Exemplo oficial da AWS (S3, "GET Object", Signature Version 4): a assinatura tem de dar o mesmo valor. */
    @Test
    void assinaturaS3IgualAoExemploDaAws() {
        Map<String, String> h = new TreeMap<>();
        h.put("host", "examplebucket.s3.amazonaws.com");
        h.put("range", "bytes=0-9");
        h.put("x-amz-content-sha256", "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        h.put("x-amz-date", "20130524T000000Z");
        String a = ArmazenamentoS3.assinar("GET", "/test.txt", "", h,
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "20130524T000000Z",
                "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "us-east-1", "s3");
        assertEquals("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request,"
                + "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date,"
                + "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41", a);
    }

    @Test
    void pastaGuardaELeEPrendeAsReferencias() throws Exception {
        Path dir = Files.createTempDirectory("arquivo");
        ArmazenamentoPasta p = new ArmazenamentoPasta(dir.toString());
        String ref = p.guardar("abc-123", "../../etc/passwd", "ola".getBytes(StandardCharsets.UTF_8));
        assertTrue(ref.startsWith("arquivo://envios/abc-123/"));
        assertArrayEquals("ola".getBytes(StandardCharsets.UTF_8), p.ler(ref));
        assertThrows(java.io.IOException.class, () -> p.ler("arquivo://../../x"));
        assertThrows(IllegalArgumentException.class, () -> p.guardar("../x", "a", new byte[1]));
    }

    @Test
    void s3RecusaReferenciasDeOutroContentor() {
        ArmazenamentoS3 s3 = new ArmazenamentoS3("http://minio:9000", "mapq-envios", "u", "k", "us-east-1");
        assertThrows(java.io.IOException.class, () -> s3.ler("s3://outro/envios/a/b.zip"));
        assertThrows(java.io.IOException.class, () -> s3.ler("s3://mapq-envios/../segredo"));
    }
}
