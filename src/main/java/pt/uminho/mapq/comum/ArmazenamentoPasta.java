package pt.uminho.mapq.comum;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Armazenamento numa pasta local, só para correr o MAP-Q num único processo, sem MinIO. */
public final class ArmazenamentoPasta extends ArmazenamentoObjetos {

    private static final String PREFIXO = "arquivo://";
    private final Path raiz;

    public ArmazenamentoPasta(String raiz) {
        this.raiz = Path.of(raiz);
    }

    @Override
    public String guardar(String idEnvio, String nomeFicheiro, byte[] dados) throws IOException {
        String chave = chave(idEnvio, nomeFicheiro);
        Path destino = raiz.resolve(chave);
        Files.createDirectories(destino.getParent());
        Path tmp = Files.createTempFile(destino.getParent(), ".a-guardar", ".tmp");
        Files.write(tmp, dados);
        Files.move(tmp, destino, StandardCopyOption.ATOMIC_MOVE);
        return PREFIXO + chave;
    }

    @Override
    public byte[] ler(String referencia) throws IOException {
        if (referencia == null || !referencia.startsWith(PREFIXO)) {
            throw new NoSuchFileException(String.valueOf(referencia), null, "referência inválida");
        }
        Path p = raiz.resolve(referencia.substring(PREFIXO.length())).normalize();
        if (!p.startsWith(raiz.normalize())) {
            throw new NoSuchFileException(referencia, null, "referência fora do arquivo");
        }
        return Files.readAllBytes(p); // NoSuchFileException se não existir
    }
}
