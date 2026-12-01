package pt.uminho.mapq.comum;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/**
 * Acesso aos objetos de dados do 4SRS na base de dados relacional (PostgreSQL), por JDBC.
 * Cada método diz que objeto de dados lê ou escreve. Os Resultados de qualidade só são acrescentados (DC8).
 */
public final class BaseDados {

    public record Fonte(String id, String nome, String dataset, String contacto) {
    }

    private final String url;
    private final String utilizador;
    private final String password;

    public BaseDados(String url, String utilizador, String password) {
        this.url = url;
        this.utilizador = utilizador;
        this.password = password;
    }

    public static BaseDados daConfiguracao() {
        return new BaseDados(Config.dbUrl(), Config.dbUtilizador(), Config.dbPassword());
    }

    private Connection ligar() throws SQLException {
        return DriverManager.getConnection(url, utilizador, password);
    }

    // ---------------------------------------------------------------- {UC12.3.d} Registo de fontes

    public Optional<Fonte> autenticarFonte(String id, String chave) throws SQLException {
        if (id == null || chave == null) {
            return Optional.empty();
        }
        String sql = "SELECT id, nome, dataset, contacto FROM fontes WHERE id = ? AND chave_sha256 = ? AND ativa";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, sha256(chave));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Fonte(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4))) : Optional.empty();
            }
        }
    }

    public Optional<String> contactoDaFonte(String id) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement("SELECT contacto FROM fontes WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        }
    }

    // ---------------------------------------------------------------- {UC1.4.d} Arquivo de envios

    public void registarEnvio(String id, Fonte fonte, Formato formato, String referencia, String nomeFicheiro,
                              long tamanho) throws SQLException {
        String sql = "INSERT INTO envios (id, fonte, dataset, formato, referencia, nome_ficheiro, tamanho, estado, "
                + "recebido_em, atualizado_em) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())";
        try (Connection c = ligar()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, id);
                ps.setString(2, fonte.id());
                ps.setString(3, fonte.dataset());
                ps.setString(4, formato.name());
                ps.setString(5, referencia);
                ps.setString(6, nomeFicheiro);
                ps.setLong(7, tamanho);
                ps.setString(8, EstadoEnvio.EM_VALIDACAO.name());
                ps.executeUpdate();
            }
            registarTransicao(c, id, null, EstadoEnvio.EM_VALIDACAO, "envio recebido");
            c.commit();
        }
    }

    public Optional<EstadoEnvio> estadoDoEnvio(String id) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement("SELECT estado FROM envios WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(EstadoEnvio.valueOf(rs.getString(1))) : Optional.empty();
            }
        }
    }

    /**
     * Muda o estado só se ainda estiver no estado esperado (evita que duas réplicas mudem o mesmo envio ao mesmo
     * tempo). Devolve falso se outro pedido já o mudou.
     */
    public boolean mudarEstado(String id, EstadoEnvio de, EstadoEnvio para, String motivo) throws SQLException {
        try (Connection c = ligar()) {
            c.setAutoCommit(false);
            int n;
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE envios SET estado = ?, atualizado_em = now() WHERE id = ? AND estado = ?")) {
                ps.setString(1, para.name());
                ps.setString(2, id);
                ps.setString(3, de.name());
                n = ps.executeUpdate();
            }
            if (n == 1) {
                registarTransicao(c, id, de, para, motivo);
            }
            c.commit();
            return n == 1;
        }
    }

    private void registarTransicao(Connection c, String id, EstadoEnvio de, EstadoEnvio para, String motivo)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO transicoes (envio_id, de, para, motivo) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, id);
            ps.setString(2, de == null ? null : de.name());
            ps.setString(3, para.name());
            ps.setString(4, motivo);
            ps.executeUpdate();
        }
    }

    // ---------------------------------------------------------------- {UC11.1.d} Regras de qualidade

    public RegrasQualidade regrasAtivas() throws SQLException {
        String sql = "SELECT versao, dias_aviso_expiracao, limiar_bom, limiar_aceitavel, penalizacao_erro, "
                + "penalizacao_aviso, peso_completude, peso_valores, peso_atualidade, peso_consistencia, "
                + "peso_conformidade, max_ocorrencias_por_regra FROM regras_qualidade WHERE ativa "
                + "ORDER BY criada_em DESC LIMIT 1";
        try (Connection c = ligar(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next()) {
                return RegrasQualidade.porOmissao();
            }
            Map<Dimensao, Double> pesos = new EnumMap<>(Dimensao.class);
            pesos.put(Dimensao.COMPLETUDE, rs.getDouble(7));
            pesos.put(Dimensao.VALORES, rs.getDouble(8));
            pesos.put(Dimensao.ATUALIDADE, rs.getDouble(9));
            pesos.put(Dimensao.CONSISTENCIA, rs.getDouble(10));
            pesos.put(Dimensao.CONFORMIDADE, rs.getDouble(11));
            return new RegrasQualidade(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5),
                    rs.getInt(6), pesos, rs.getInt(12));
        }
    }

    // ---------------------------------------------------------------- {UC2.1.d} Resultados de qualidade

    public boolean jaValidado(String envioId) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM validacoes WHERE envio_id = ?")) {
            ps.setString(1, envioId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Acrescenta as falhas de uma validação. Nunca altera resultados anteriores (DC8). */
    public void gravarResultados(String envioId, String versaoRegras, List<Falha> falhas) throws SQLException {
        try (Connection c = ligar()) {
            c.setAutoCommit(false);
            try (PreparedStatement v = c.prepareStatement(
                    "INSERT INTO validacoes (envio_id, versao_regras, falhas) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")) {
                v.setString(1, envioId);
                v.setString(2, versaoRegras);
                v.setInt(3, falhas.size());
                if (v.executeUpdate() == 0) {
                    c.rollback();
                    return; // já validado (mensagem repetida): não duplica resultados
                }
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO resultados (envio_id, versao_regras, dimensao, "
                    + "regra, gravidade, ficheiro, linha, mensagem) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                for (Falha f : falhas) {
                    ps.setString(1, envioId);
                    ps.setString(2, versaoRegras);
                    ps.setString(3, f.dimensao().name());
                    ps.setString(4, f.regra());
                    ps.setString(5, f.gravidade().name());
                    ps.setString(6, f.ficheiro());
                    ps.setInt(7, f.linha());
                    ps.setString(8, f.mensagem());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            c.commit();
        }
    }

    public List<Falha> falhasDoEnvio(String envioId) throws SQLException {
        List<Falha> out = new ArrayList<>();
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement("SELECT dimensao, regra, gravidade, "
                + "ficheiro, linha, mensagem FROM resultados WHERE envio_id = ? ORDER BY id")) {
            ps.setString(1, envioId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Falha(Dimensao.valueOf(rs.getString(1)), rs.getString(2),
                            Gravidade.valueOf(rs.getString(3)), rs.getString(4), rs.getInt(5), rs.getString(6)));
                }
            }
        }
        return out;
    }

    public void gravarClassificacao(String envioId, String versaoRegras, Classificacao cl) throws SQLException {
        String sql = "INSERT INTO classificacoes (envio_id, versao_regras, bloqueante, pontuacao, selo, completude, "
                + "valores, atualidade, consistencia, conformidade) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (envio_id) DO NOTHING";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, envioId);
            ps.setString(2, versaoRegras);
            ps.setBoolean(3, cl.bloqueante());
            ps.setInt(4, cl.pontuacao());
            ps.setString(5, cl.selo() == null ? null : cl.selo().name());
            int i = 6;
            for (Dimensao d : Dimensao.values()) {
                ps.setInt(i++, cl.porDimensao().getOrDefault(d, 0));
            }
            ps.executeUpdate();
        }
    }

    // ---------------------------------------------------------------- {UC1.1.d} Catálogo de datasets

    /** Selo e pontuação atuais do dataset: ao contrário dos resultados, mudam com o tempo. */
    public void atualizarCatalogo(String dataset, String envioId, Classificacao cl) throws SQLException {
        String sql = "INSERT INTO catalogo (dataset, ultimo_envio, selo, pontuacao, atualizado_em) "
                + "VALUES (?, ?, ?, ?, now()) ON CONFLICT (dataset) DO UPDATE SET ultimo_envio = EXCLUDED.ultimo_envio, "
                + "selo = EXCLUDED.selo, pontuacao = EXCLUDED.pontuacao, atualizado_em = now()";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, dataset);
            ps.setString(2, envioId);
            ps.setString(3, cl.selo().name());
            ps.setInt(4, cl.pontuacao());
            ps.executeUpdate();
        }
    }

    // ---------------------------------------------------------------- {UC5.1.d} Registo de alertas

    public long registarAlerta(String envioId, String fonte, String dataset, boolean bloqueante, String motivo)
            throws SQLException {
        String sql = "INSERT INTO alertas (envio_id, fonte, dataset, tipo, motivo) VALUES (?, ?, ?, ?, ?)";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, envioId);
            ps.setString(2, fonte);
            ps.setString(3, dataset);
            ps.setString(4, bloqueante ? "FALHA_BLOQUEANTE" : "SELO_BAIXO");
            ps.setString(5, motivo);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    public void registarAviso(long alertaId, String destinatario, String canal, String texto) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO avisos (alerta_id, destinatario, canal, texto) VALUES (?, ?, ?, ?)")) {
            ps.setLong(1, alertaId);
            ps.setString(2, destinatario);
            ps.setString(3, canal);
            ps.setString(4, texto);
            ps.executeUpdate();
        }
    }

    // ---------------------------------------------------------------- consulta (UC6.1, UC6.2)

    public Optional<Map<String, Object>> consultarEnvio(String id) throws SQLException {
        try (Connection c = ligar()) {
            Map<String, Object> r = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id, fonte, dataset, formato, nome_ficheiro, tamanho, "
                    + "estado, recebido_em, atualizado_em FROM envios WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    r.put("id", rs.getString(1));
                    r.put("fonte", rs.getString(2));
                    r.put("dataset", rs.getString(3));
                    r.put("formato", rs.getString(4));
                    r.put("ficheiro", rs.getString(5));
                    r.put("tamanho", rs.getLong(6));
                    r.put("estado", EstadoEnvio.valueOf(rs.getString(7)).descricao());
                    r.put("recebidoEm", String.valueOf(rs.getTimestamp(8).toInstant()));
                    r.put("atualizadoEm", String.valueOf(rs.getTimestamp(9).toInstant()));
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT bloqueante, pontuacao, selo, completude, valores, "
                    + "atualidade, consistencia, conformidade, versao_regras FROM classificacoes WHERE envio_id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        Map<String, Object> cl = new LinkedHashMap<>();
                        cl.put("rejeitado", rs.getBoolean(1));
                        cl.put("pontuacao", rs.getInt(2));
                        cl.put("selo", rs.getString(3));
                        Map<String, Object> dims = new LinkedHashMap<>();
                        dims.put("completude", rs.getInt(4));
                        dims.put("valores", rs.getInt(5));
                        dims.put("atualidade", rs.getInt(6));
                        dims.put("consistencia", rs.getInt(7));
                        dims.put("conformidade", rs.getInt(8));
                        cl.put("porDimensao", dims);
                        cl.put("versaoRegras", rs.getString(9));
                        r.put("classificacao", cl);
                    }
                }
            }
            List<Map<String, Object>> falhas = new ArrayList<>();
            for (Falha f : falhasDoEnvio(id)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dimensao", f.dimensao().name().toLowerCase());
                m.put("regra", f.regra());
                m.put("gravidade", f.gravidade().name().toLowerCase());
                m.put("ficheiro", f.ficheiro());
                m.put("linha", f.linha());
                m.put("mensagem", f.mensagem());
                falhas.add(m);
                if (falhas.size() == 200) {
                    break;
                }
            }
            r.put("falhas", falhas);
            List<Map<String, Object>> historico = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT para, em, motivo FROM transicoes WHERE envio_id = ? ORDER BY id")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> t = new LinkedHashMap<>();
                        t.put("estado", EstadoEnvio.valueOf(rs.getString(1)).descricao());
                        t.put("em", String.valueOf(rs.getTimestamp(2).toInstant()));
                        t.put("motivo", rs.getString(3));
                        historico.add(t);
                    }
                }
            }
            r.put("historico", historico);
            return Optional.of(r);
        }
    }

    // ---------------------------------------------------------------- listas para a interface web

    /** Últimos envios, com o selo e a pontuação (UC6.2 Consultar histórico de envios). */
    public List<Map<String, Object>> listarEnvios(int limite) throws SQLException {
        String sql = "SELECT e.id, e.fonte, e.dataset, e.formato, e.nome_ficheiro, e.tamanho, e.estado, e.recebido_em, "
                + "e.atualizado_em, c.bloqueante, c.pontuacao, c.selo, v.falhas FROM envios e "
                + "LEFT JOIN classificacoes c ON c.envio_id = e.id LEFT JOIN validacoes v ON v.envio_id = e.id "
                + "ORDER BY e.recebido_em DESC LIMIT ?";
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, limite);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString(1));
                    m.put("fonte", rs.getString(2));
                    m.put("dataset", rs.getString(3));
                    m.put("formato", rs.getString(4));
                    m.put("ficheiro", rs.getString(5));
                    m.put("tamanho", rs.getLong(6));
                    m.put("estado", rs.getString(7));
                    m.put("recebidoEm", String.valueOf(rs.getTimestamp(8).toInstant()));
                    m.put("atualizadoEm", String.valueOf(rs.getTimestamp(9).toInstant()));
                    Object bloq = rs.getObject(10);
                    m.put("rejeitado", bloq == null ? null : rs.getBoolean(10));
                    m.put("pontuacao", rs.getObject(11) == null ? null : rs.getInt(11));
                    m.put("selo", rs.getString(12));
                    m.put("falhas", rs.getObject(13) == null ? null : rs.getInt(13));
                    out.add(m);
                }
            }
        }
        return out;
    }

    /** Selo e pontuação atuais de cada dataset ({UC1.1.d} Catálogo de datasets). */
    public List<Map<String, Object>> listarCatalogo() throws SQLException {
        String sql = "SELECT k.dataset, f.nome, k.selo, k.pontuacao, k.atualizado_em, k.ultimo_envio FROM catalogo k "
                + "LEFT JOIN fontes f ON f.dataset = k.dataset ORDER BY k.dataset";
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = ligar(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dataset", rs.getString(1));
                m.put("operador", rs.getString(2));
                m.put("selo", rs.getString(3));
                m.put("pontuacao", rs.getInt(4));
                m.put("atualizadoEm", String.valueOf(rs.getTimestamp(5).toInstant()));
                m.put("ultimoEnvio", rs.getString(6));
                out.add(m);
            }
        }
        return out;
    }

    /** Fontes registadas, para a lista do ecrã de submissão. */
    public List<Map<String, Object>> listarFontes() throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = ligar(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, nome, dataset FROM fontes WHERE ativa ORDER BY nome")) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getString(1));
                m.put("nome", rs.getString(2));
                m.put("dataset", rs.getString(3));
                out.add(m);
            }
        }
        return out;
    }

    /** Últimos avisos enviados aos publicadores. */
    public List<Map<String, Object>> listarAvisos(int limite) throws SQLException {
        String sql = "SELECT v.id, a.tipo, a.envio_id, a.dataset, v.destinatario, v.texto, v.enviado_em FROM avisos v "
                + "JOIN alertas a ON a.id = v.alerta_id WHERE v.canal = 'email' ORDER BY v.id DESC LIMIT ?";
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, limite);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong(1));
                    m.put("tipo", rs.getString(2));
                    m.put("envio", rs.getString(3));
                    m.put("dataset", rs.getString(4));
                    m.put("destinatario", rs.getString(5));
                    m.put("texto", rs.getString(6));
                    m.put("enviadoEm", String.valueOf(rs.getTimestamp(7).toInstant()));
                    out.add(m);
                }
            }
        }
        return out;
    }

    static String sha256(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
