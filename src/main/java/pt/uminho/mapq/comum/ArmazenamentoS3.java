package pt.uminho.mapq.comum;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Cliente do nó "Armazenamento de objetos" do M2 (armazenamento compatível com S3; no M3, o MinIO).
 * Usa a API S3 (PUT e GET de objetos) com a assinatura AWS Signature Version 4, sem bibliotecas extra.
 * A referência que segue nas mensagens é s3://{contentor}/envios/{id}/{ficheiro} (DC4).
 */
public final class ArmazenamentoS3 extends ArmazenamentoObjetos {

    private static final String PREFIXO = "s3://";
    private static final DateTimeFormatter DATA_HORA = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    private final URI base;
    private final String contentor;
    private final String utilizador;
    private final String chaveSecreta;
    private final String regiao;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private volatile boolean contentorPronto;

    public ArmazenamentoS3(String url, String contentor, String utilizador, String chaveSecreta, String regiao) {
        this.base = URI.create(url.endsWith("/") ? url.substring(0, url.length() - 1) : url);
        this.contentor = contentor;
        this.utilizador = utilizador;
        this.chaveSecreta = chaveSecreta;
        this.regiao = regiao;
    }

    @Override
    public String guardar(String idEnvio, String nomeFicheiro, byte[] dados) throws IOException {
        String chave = chave(idEnvio, nomeFicheiro);
        garantirContentor();
        HttpResponse<byte[]> r = pedido("PUT", "/" + contentor + "/" + chave, dados);
        if (r.statusCode() != 200) {
            throw new IOException("O armazenamento de objetos recusou o ficheiro (HTTP " + r.statusCode() + "): "
                    + new String(r.body(), StandardCharsets.UTF_8));
        }
        return PREFIXO + contentor + "/" + chave;
    }

    @Override
    public byte[] ler(String referencia) throws IOException {
        String inicio = PREFIXO + contentor + "/";
        if (referencia == null || !referencia.startsWith(inicio)) {
            throw new NoSuchFileException(String.valueOf(referencia), null, "referência inválida");
        }
        String chave = referencia.substring(inicio.length());
        if (!chave.matches("envios/[A-Za-z0-9-]+/[A-Za-z0-9._-]+")) {
            throw new NoSuchFileException(referencia, null, "referência fora do arquivo");
        }
        HttpResponse<byte[]> r = pedido("GET", "/" + contentor + "/" + chave, new byte[0]);
        if (r.statusCode() == 404) {
            // permanente: o ficheiro não existe, tentar de novo não adianta (ver ErrosPassageiros)
            throw new NoSuchFileException(referencia, null, "não existe no armazenamento de objetos");
        }
        if (r.statusCode() != 200) {
            throw new IOException("O armazenamento de objetos respondeu HTTP " + r.statusCode() + " ao ler " + referencia);
        }
        return r.body();
    }

    /** Cria o contentor de ficheiros na primeira utilização (se já existir, o S3 responde 409 e segue-se). */
    private synchronized void garantirContentor() throws IOException {
        if (contentorPronto) {
            return;
        }
        HttpResponse<byte[]> r = pedido("PUT", "/" + contentor, new byte[0]);
        if (r.statusCode() != 200 && r.statusCode() != 409) {
            throw new IOException("Não foi possível criar o contentor " + contentor + " (HTTP " + r.statusCode() + ")");
        }
        contentorPronto = true;
    }

    private HttpResponse<byte[]> pedido(String metodo, String caminho, byte[] corpo) throws IOException {
        String anfitriao = base.getPort() < 0 ? base.getHost() : base.getHost() + ":" + base.getPort();
        String agora = ZonedDateTime.now(ZoneOffset.UTC).format(DATA_HORA);
        String resumo = hex(sha256(corpo));

        Map<String, String> cabecalhos = new TreeMap<>();
        cabecalhos.put("host", anfitriao);
        cabecalhos.put("x-amz-content-sha256", resumo);
        cabecalhos.put("x-amz-date", agora);
        String autorizacao = assinar(metodo, caminho, "", cabecalhos, resumo, agora, utilizador, chaveSecreta,
                regiao, "s3");

        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(base + caminho))
                .timeout(Duration.ofSeconds(30))
                .header("x-amz-content-sha256", resumo)
                .header("x-amz-date", agora)
                .header("Authorization", autorizacao);
        req = "PUT".equals(metodo)
                ? req.PUT(HttpRequest.BodyPublishers.ofByteArray(corpo)).header("Content-Type", "application/octet-stream")
                : req.GET();
        try {
            return http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Pedido ao armazenamento de objetos interrompido", ex);
        }
    }

    /**
     * Cabeçalho Authorization da AWS Signature Version 4. Os nomes dos cabeçalhos vêm em minúsculas e
     * ordenados (TreeMap); o caminho já vem codificado.
     */
    static String assinar(String metodo, String caminho, String consulta, Map<String, String> cabecalhos,
            String resumoCorpo, String dataHora, String utilizador, String chaveSecreta, String regiao,
            String servico) {
        StringBuilder canonicos = new StringBuilder();
        StringBuilder assinados = new StringBuilder();
        for (Map.Entry<String, String> c : new TreeMap<>(cabecalhos).entrySet()) {
            canonicos.append(c.getKey()).append(':').append(c.getValue().trim()).append('\n');
            if (assinados.length() > 0) {
                assinados.append(';');
            }
            assinados.append(c.getKey());
        }
        String pedidoCanonico = metodo + "\n" + caminho + "\n" + consulta + "\n" + canonicos + "\n" + assinados
                + "\n" + resumoCorpo;
        String dia = dataHora.substring(0, 8);
        String ambito = dia + "/" + regiao + "/" + servico + "/aws4_request";
        String texto = "AWS4-HMAC-SHA256\n" + dataHora + "\n" + ambito + "\n"
                + hex(sha256(pedidoCanonico.getBytes(StandardCharsets.UTF_8)));
        byte[] k = hmac(("AWS4" + chaveSecreta).getBytes(StandardCharsets.UTF_8), dia);
        k = hmac(k, regiao);
        k = hmac(k, servico);
        k = hmac(k, "aws4_request");
        String assinatura = hex(hmac(k, texto));
        return "AWS4-HMAC-SHA256 Credential=" + utilizador + "/" + ambito + ",SignedHeaders=" + assinados
                + ",Signature=" + assinatura;
    }

    private static byte[] sha256(byte[] dados) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(dados);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static byte[] hmac(byte[] chave, String texto) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(chave, "HmacSHA256"));
            return mac.doFinal(texto.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }
}
