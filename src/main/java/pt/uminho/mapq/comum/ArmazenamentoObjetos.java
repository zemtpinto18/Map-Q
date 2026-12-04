package pt.uminho.mapq.comum;

import java.io.IOException;

/**
 * Armazenamento dos ficheiros originais, fora das mensagens (DC4): a mensagem leva só a referência.
 *
 * Na vista física do M2 é o nó "Armazenamento de objetos" (armazenamento compatível com S3, contentores de
 * ficheiros), a que os nós chegam por HTTPS com a API S3: ver {@link ArmazenamentoS3}, usado com o MinIO no
 * docker-compose. Sem S3_URL (por exemplo, a correr tudo num só processo durante o desenvolvimento) os
 * ficheiros ficam numa pasta local ({@link ArmazenamentoPasta}).
 * Os ficheiros nunca são alterados depois de guardados (RNF16, DC8).
 */
public abstract class ArmazenamentoObjetos {

    /** Guarda o ficheiro e devolve a referência que segue na mensagem envioRegistado. */
    public abstract String guardar(String idEnvio, String nomeFicheiro, byte[] dados) throws IOException;

    /** Lê o ficheiro a partir da referência que veio na mensagem. */
    public abstract byte[] ler(String referencia) throws IOException;

    public static ArmazenamentoObjetos daConfiguracao() {
        String url = Config.s3Url();
        if (url.isBlank()) {
            return new ArmazenamentoPasta(Config.arquivoDir());
        }
        return new ArmazenamentoS3(url, Config.s3Contentor(), Config.s3Utilizador(), Config.s3Chave(),
                Config.s3Regiao());
    }

    /** Chave do objeto: envios/{id do envio}/{nome do ficheiro}. */
    static String chave(String idEnvio, String nomeFicheiro) {
        if (idEnvio == null || !idEnvio.matches("[A-Za-z0-9-]+")) {
            throw new IllegalArgumentException("Identificador de envio inválido: " + idEnvio);
        }
        return "envios/" + idEnvio + "/" + nomeSeguro(nomeFicheiro);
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
