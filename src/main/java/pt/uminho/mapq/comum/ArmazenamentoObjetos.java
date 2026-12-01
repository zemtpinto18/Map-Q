package pt.uminho.mapq.comum;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Armazenamento dos ficheiros originais, fora das mensagens (DC4): a mensagem leva só a referência.
 *
 * No M3 é um volume partilhado entre os nós (simples de correr numa máquina). Na arquitetura do M2 é um
 * armazenamento de objetos com API S3 (MinIO); trocar é implementar estes dois métodos com o cliente S3.
 * Os ficheiros nunca são alterados depois de guardados (RNF16, DC8).
 */
public final class ArmazenamentoObjetos {

    private static final String PREFIXO = "arquivo://";
    private final Path raiz;

    public ArmazenamentoObjetos(String raiz) {
        this.raiz = Path.of(raiz);
    }

    /** Guarda o ficheiro e devolve a referência que segue na mensagem envioRegistado. */
    public String guardar(String idEnvio, String nomeFicheiro, byte[] dados) throws IOException {
        String nome = nomeSeguro(nomeFicheiro);
        Path dir = raiz.resolve("envios").resolve(idEnvio);
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, ".a-guardar", ".tmp");
        Files.write(tmp, dados);
        Files.move(tmp, dir.resolve(nome), StandardCopyOption.ATOMIC_MOVE);
        return PREFIXO + "envios/" + idEnvio + "/" + nome;
    }

    public byte[] ler(String referencia) throws IOException {
        if (referencia == null || !referencia.startsWith(PREFIXO)) {
            throw new IOException("Referência inválida: " + referencia);
        }
        Path p = raiz.resolve(referencia.substring(PREFIXO.length())).normalize();
        if (!p.startsWith(raiz.normalize())) {
            throw new IOException("Referência fora do arquivo: " + referencia);
        }
        return Files.readAllBytes(p);
    }

    static String nomeSeguro(String nome) {
        if (nome == null || nome.isBlank()) {
            return "ficheiro";
        }
        String base = nome.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        base = base.replaceAll("[^A-Za-z0-9._-]", "_");
        return base.isEmpty() || base.startsWith(".") ? "ficheiro" + base : base;
    }
}
