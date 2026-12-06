package pt.uminho.mapq.avaliacao.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;

/** Leitura dos ficheiros GTFS: CSV com aspas, fins de linha do Windows e limite de tamanho. */
class FeedGtfsTest {

    @Test
    void leCsvComAspasEFinsDeLinhaWindows() throws Exception {
        FeedGtfs.Tabela t = FeedGtfs.lerCsv("stops.txt",
                "﻿stop_id,stop_name,stop_lat\r\nS1,\"Avenida \"\"Central\"\", Braga\",41.5\r\n\r\nS2,\"Linha\ncom quebra\",41.6");
        assertEquals(2, t.linhas().size());
        assertEquals("S1", t.linhas().get(0).get("stop_id"));               // a marca BOM é ignorada
        assertEquals("Avenida \"Central\", Braga", t.linhas().get(0).get("stop_name"));
        assertEquals("Linha\ncom quebra", t.linhas().get(1).get("stop_name"));
        assertEquals("41.6", t.linhas().get(1).getOrDefault("stop_lat", "x"));
        assertTrue(t.temColuna("stop_lat"));
        assertEquals(null, t.linhas().get(0).get("nao_existe"));
    }

    @Test
    void linhaCurtaDaValoresVazios() throws Exception {
        FeedGtfs.Tabela t = FeedGtfs.lerCsv("x.txt", "a,b,c\n1,2\n");
        assertEquals("", t.linhas().get(0).get("c"));
    }

    @Test
    void zipDemasiadoGrandeERecusado() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry("stops.txt"));
            z.write("stop_id\n".repeat(1000).getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
        }
        assertThrows(FeedGtfs.DemasiadoGrande.class, () -> FeedGtfs.ler(out.toByteArray(), 1000));
    }
}
