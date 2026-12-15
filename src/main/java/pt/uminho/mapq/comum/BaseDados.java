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
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import pt.uminho.mapq.avaliacao.ClassificadorQualidade.Classificacao;
import pt.uminho.mapq.avaliacao.Falha;
import pt.uminho.mapq.avaliacao.Falha.Dimensao;
import pt.uminho.mapq.avaliacao.Falha.Gravidade;
import pt.uminho.mapq.avaliacao.RegrasQualidade;

/**
 * Acesso aos objetos de dados do 4SRS na base de dados relacional (PostgreSQL), por JDBC.
 * Cada método diz que objeto de dados lê ou escreve. Os Resultados de qualidade só são acrescentados (DC8).
 */
public class BaseDados {

    public record Fonte(String id, String nome, String contacto) {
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
        String sql = "SELECT id, nome, contacto FROM fontes WHERE id = ? AND chave_sha256 = ? AND ativa";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, sha256(chave));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Fonte(rs.getString(1), rs.getString(2), rs.getString(3)))
                        : Optional.empty();
            }
        }
    }

    /** RFT03: todas as tentativas de envio ficam registadas, também as recusadas (UC1.2 2a, UC1.3 2a, UC1.1 4b). */
    public void registarTentativaRecusada(String fonte, String nomeFicheiro, long tamanho, int codigoHttp,
                                          String motivo) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement("INSERT INTO tentativas_recusadas "
                + "(fonte, nome_ficheiro, tamanho, codigo_http, motivo) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, fonte);
            ps.setString(2, nomeFicheiro);
            ps.setLong(3, tamanho);
            ps.setInt(4, codigoHttp);
            ps.setString(5, motivo);
            ps.executeUpdate();
        }
    }

    /** Os datasets da fonte com este formato (uma fonte pode ter vários datasets, até do mesmo formato). */
    public List<String> datasetsDaFonte(String fonte, Formato formato) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "SELECT dataset FROM catalogo WHERE fonte = ? AND formato = ? ORDER BY dataset")) {
            ps.setString(1, fonte);
            ps.setString(2, formato.name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return out;
    }

    /** A fonte e o formato de um dataset do catalogo ({fonte, formato}), se existir. */
    public Optional<String[]> fonteEFormatoDoDataset(String dataset) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "SELECT fonte, formato FROM catalogo WHERE dataset = ?")) {
            ps.setString(1, dataset);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new String[] {rs.getString(1), rs.getString(2)}) : Optional.empty();
            }
        }
    }

    /** Formatos que a fonte pode enviar (um por dataset registado), para a mensagem de recusa. */
    public List<String> formatosDaFonte(String fonte) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "SELECT formato, dataset FROM catalogo WHERE fonte = ? ORDER BY formato")) {
            ps.setString(1, fonte);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1) + " (" + rs.getString(2) + ")");
                }
            }
        }
        return out;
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

    public void registarEnvio(String id, Fonte fonte, String dataset, Formato formato, String referencia,
                              String nomeFicheiro, long tamanho) throws SQLException {
        String sql = "INSERT INTO envios (id, fonte, dataset, formato, referencia, nome_ficheiro, tamanho, estado, "
                + "recebido_em, atualizado_em) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())";
        try (Connection c = ligar()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, id);
                ps.setString(2, fonte.id());
                ps.setString(3, dataset);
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

    /** O ficheiro original de um envio: referência no armazenamento, nome e estado. */
    public record FicheiroDoEnvio(String referencia, String nome, EstadoEnvio estado) {
    }

    public Optional<FicheiroDoEnvio> ficheiroDoEnvio(String id) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "SELECT referencia, nome_ficheiro, estado FROM envios WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new FicheiroDoEnvio(rs.getString(1), rs.getString(2),
                        EstadoEnvio.valueOf(rs.getString(3)))) : Optional.empty();
            }
        }
    }

    /**
     * Dias entre envios seguidos do mesmo dataset, até este envio, do mais recente para o mais antigo: o primeiro
     * é o intervalo entre este envio e o anterior. Para a regularidade de envio (RN11, RN08; UC2.6.1, passo 3).
     * Vazio se é o primeiro envio do dataset.
     */
    public List<Integer> intervalosAteEnvio(String envioId, int quantos) throws SQLException {
        String sql = "SELECT x.recebido_em FROM envios e JOIN envios x ON x.dataset = e.dataset "
                + "AND x.recebido_em <= e.recebido_em WHERE e.id = ? ORDER BY x.recebido_em DESC LIMIT ?";
        List<Long> instantes = new ArrayList<>();
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, envioId);
            ps.setInt(2, Math.max(1, quantos) + 1);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    instantes.add(rs.getTimestamp(1).getTime());
                }
            }
        }
        List<Integer> dias = new ArrayList<>();
        for (int i = 1; i < instantes.size(); i++) {
            dias.add((int) Math.floor((instantes.get(i - 1) - instantes.get(i)) / 86_400_000.0));
        }
        return dias;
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

    private static final String COLUNAS_REGRAS = "SELECT versao, dias_aviso_expiracao, dias_regularidade, "
            + "intervalos_regularidade, penalizacao_importante, penalizacao_aviso, peso_completude, peso_valores, "
            + "peso_atualidade, peso_consistencia, peso_conformidade, peso_regularidade, minimo_bom, minimo_aceitavel, "
            + "minimo_fraco, minimo_desatualizado, max_ocorrencias_por_regra, ativa, criada_em, criada_por, descricao, "
            + "regras_desligadas "
            + "FROM regras_qualidade ";

    /** O conjunto de regras ativo (o mais recente). */
    public RegrasQualidade regrasAtivas() throws SQLException {
        try (Connection c = ligar(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(COLUNAS_REGRAS + "WHERE ativa ORDER BY criada_em DESC LIMIT 1")) {
            return rs.next() ? regras(rs) : RegrasQualidade.porOmissao();
        }
    }

    /**
     * Uma versão concreta das regras. O Classificador usa a mesma versão com que o envio foi validado, para o
     * resultado não depender de uma mudança de regras a meio (RNF06, RFT04).
     */
    public RegrasQualidade regras(String versao) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(COLUNAS_REGRAS + "WHERE versao = ?")) {
            ps.setString(1, versao);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? regras(rs) : regrasAtivas();
            }
        }
    }

    private static RegrasQualidade regras(ResultSet rs) throws SQLException {
        Map<Dimensao, Double> pesos = new EnumMap<>(Dimensao.class);
        int i = 7;
        for (Dimensao d : Dimensao.values()) { // pela ordem do enumerado: completude ... regularidade
            pesos.put(d, rs.getDouble(i++));
        }
        return new RegrasQualidade(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5),
                rs.getInt(6), pesos, rs.getInt(13), rs.getInt(14), rs.getInt(15), rs.getInt(16), rs.getInt(17),
                desligadas(rs.getString(22)));
    }

    /** UC11.4: as regras desligadas guardam-se como códigos separados por vírgulas (ex.: "F03,K08"). */
    private static Set<String> desligadas(String texto) {
        Set<String> s = new TreeSet<>();
        if (texto != null) {
            for (String c : texto.split(",")) {
                if (!c.isBlank()) {
                    s.add(c.trim());
                }
            }
        }
        return s;
    }

    /** Todas as versões das regras, da mais recente para a mais antiga (UC11.0: histórico das alterações). */
    public List<Map<String, Object>> listarVersoesRegras() throws SQLException {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = ligar(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(COLUNAS_REGRAS + "ORDER BY criada_em DESC")) {
            while (rs.next()) {
                Map<String, Object> m = regrasParaMapa(regras(rs));
                m.put("ativa", rs.getBoolean(18));
                m.put("criadaEm", String.valueOf(rs.getTimestamp(19).toInstant()));
                m.put("criadaPor", rs.getString(20));
                m.put("descricao", rs.getString(21));
                out.add(m);
            }
        }
        return out;
    }

    /** As regras num mapa simples, para a interface (os pesos em percentagem). */
    public static Map<String, Object> regrasParaMapa(RegrasQualidade r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("versao", r.versao());
        Map<String, Object> pesos = new LinkedHashMap<>();
        for (Dimensao d : Dimensao.values()) {
            pesos.put(d.name().toLowerCase(), Math.round(r.pesos().getOrDefault(d, 0.0) * 10000) / 100.0);
        }
        m.put("pesos", pesos);
        m.put("penalizacaoImportante", r.penalizacaoImportante());
        m.put("penalizacaoAviso", r.penalizacaoAviso());
        m.put("minimoBom", r.minimoBom());
        m.put("minimoAceitavel", r.minimoAceitavel());
        m.put("minimoFraco", r.minimoFraco());
        m.put("minimoDesatualizado", r.minimoDesatualizado());
        m.put("diasRegularidade", r.diasRegularidade());
        m.put("intervalosRegularidade", r.intervalosRegularidade());
        m.put("diasAvisoExpiracao", r.diasAvisoExpiracao());
        m.put("regrasDesligadas", new ArrayList<>(r.regrasDesligadas()));
        return m;
    }

    /** {UC11.0} O gestor do Pentágono com esta chave (perfil de configuração, RFT01, RFT02). */
    public Optional<String> autenticarGestor(String chave) throws SQLException {
        if (chave == null || chave.isBlank()) {
            return Optional.empty();
        }
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "SELECT nome FROM gestores WHERE chave_sha256 = ?")) {
            ps.setString(1, sha256(chave));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        }
    }

    /**
     * UC11.2 e UC11.3, passo 4: guarda uma versão nova das regras, que passa a ser a ativa. As anteriores ficam
     * guardadas: os envios já validados mantêm a versão com que foram avaliados (RFT04). Devolve a versão nova.
     */
    public String criarVersaoRegras(RegrasQualidade r, String gestor, String descricao) throws SQLException {
        try (Connection c = ligar()) {
            c.setAutoCommit(false);
            try {
                String versao;
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                        "SELECT count(*) FROM regras_qualidade")) {
                    rs.next();
                    versao = java.time.Year.now() + "." + (rs.getInt(1) + 3); // a primeira é a 2026.3
                }
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("UPDATE regras_qualidade SET ativa = FALSE WHERE ativa");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO regras_qualidade (versao, ativa, criada_por, "
                        + "descricao, dias_aviso_expiracao, dias_regularidade, intervalos_regularidade, "
                        + "penalizacao_importante, penalizacao_aviso, peso_completude, peso_valores, peso_atualidade, "
                        + "peso_consistencia, peso_conformidade, peso_regularidade, minimo_bom, minimo_aceitavel, "
                        + "minimo_fraco, minimo_desatualizado, max_ocorrencias_por_regra, regras_desligadas) "
                        + "VALUES (?, TRUE, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    int i = 1;
                    ps.setString(i++, versao);
                    ps.setString(i++, gestor);
                    ps.setString(i++, descricao);
                    ps.setInt(i++, r.diasAvisoExpiracao());
                    ps.setInt(i++, r.diasRegularidade());
                    ps.setInt(i++, r.intervalosRegularidade());
                    ps.setInt(i++, r.penalizacaoImportante());
                    ps.setInt(i++, r.penalizacaoAviso());
                    for (Dimensao d : Dimensao.values()) {
                        ps.setDouble(i++, r.pesos().getOrDefault(d, 0.0));
                    }
                    ps.setInt(i++, r.minimoBom());
                    ps.setInt(i++, r.minimoAceitavel());
                    ps.setInt(i++, r.minimoFraco());
                    ps.setInt(i++, r.minimoDesatualizado());
                    ps.setInt(i++, r.maxOcorrenciasPorRegra());
                    ps.setString(i, String.join(",", r.regrasDesligadas()));
                    ps.executeUpdate();
                }
                c.commit();
                return versao;
            } catch (SQLException ex) {
                c.rollback();
                throw ex;
            }
        }
    }

    /** Quantos envios o MAP-Q publicou no Portal MAP (para o painel; sobrevive aos reinícios, ao contrário do simulador). */
    public int contarPublicados() throws SQLException {
        try (Connection c = ligar(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT count(*) FROM envios WHERE estado = 'PUBLICADO'")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /**
     * UC11.4: em quantos datasets cada regra encontrou falhas no último envio (para o gestor saber que regras
     * estão a afetar dados reais antes de as desligar).
     */
    public Map<String, Integer> datasetsComFalhaPorRegra() throws SQLException {
        Map<String, Integer> out = new LinkedHashMap<>();
        try (Connection c = ligar(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT r.regra, count(DISTINCT k.dataset) FROM catalogo k JOIN resultados r ON r.envio_id = k.ultimo_envio "
                        + "GROUP BY r.regra")) {
            while (rs.next()) {
                out.put(rs.getString(1), rs.getInt(2));
            }
        }
        return out;
    }

    /** O último envio classificado de cada dataset, para simular regras novas (UC11.3, passo 3). */
    public List<Map<String, Object>> ultimosEnviosClassificados() throws SQLException {
        String sql = "SELECT k.dataset, k.nome, k.fonte, k.ultimo_envio, k.selo, k.pontuacao FROM catalogo k "
                + "WHERE k.ultimo_envio IS NOT NULL AND k.selo IS NOT NULL ORDER BY k.fonte, k.dataset";
        List<Map<String, Object>> out = new ArrayList<>();
        try (Connection c = ligar(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dataset", rs.getString(1));
                m.put("nome", rs.getString(2));
                m.put("fonte", rs.getString(3));
                m.put("envio", rs.getString(4));
                m.put("selo", rs.getString(5));
                m.put("pontuacao", rs.getInt(6));
                out.add(m);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- {UC2.1.d} Resultados de qualidade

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
        String sql = "INSERT INTO classificacoes (envio_id, versao_regras, bloqueante, pontuacao, selo, indicacao_nap, "
                + "completude, valores, atualidade, consistencia, conformidade, regularidade, media) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (envio_id) DO NOTHING";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, envioId);
            ps.setString(2, versaoRegras);
            ps.setBoolean(3, cl.bloqueante());
            ps.setInt(4, cl.pontuacao());
            ps.setString(5, cl.selo() == null ? null : cl.selo().name());
            ps.setBoolean(6, cl.indicacaoNap());
            int i = 7;
            for (Dimensao d : Dimensao.values()) { // pela ordem do enumerado: completude ... regularidade
                ps.setInt(i++, cl.porDimensao().getOrDefault(d, 0));
            }
            ps.setInt(i, cl.media());
            ps.executeUpdate();
        }
    }

    /**
     * UC7.3: o envio indicado, recebido no instante indicado, já não tem os problemas dos tipos indicados, e por isso
     * resolve os alertas abertos desses tipos no dataset que vieram de envios recebidos antes dele (uma mensagem
     * repetida de um envio antigo não resolve um alerta mais recente). Só a F6 escreve no Registo de alertas: a F4
     * pede a resolução pela mensagem resolucaoDeAlertas.
     */
    public int resolverAlertas(String dataset, String envioId, List<String> tipos, String recebidoEm)
            throws SQLException {
        if (tipos == null || tipos.isEmpty() || recebidoEm == null) {
            return 0;
        }
        String sql = "UPDATE alertas SET estado = 'resolvido', resolvido_em = now(), resolvido_por = ? "
                + "WHERE dataset = ? AND estado = 'aberto' AND tipo = ANY (?) AND envio_id <> ? "
                + "AND envio_recebido_em < ?::timestamptz";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, envioId);
            ps.setString(2, dataset);
            ps.setArray(3, c.createArrayOf("text", tipos.toArray()));
            ps.setString(4, envioId);
            ps.setString(5, recebidoEm);
            return ps.executeUpdate();
        }
    }

    /**
     * UC7.3 Consultar alertas ativos: os alertas por resolver (todos) e os resolvidos mais recentes, com o dataset,
     * a fonte, o tipo, a gravidade, a antiguidade, o email enviado e, nos resolvidos, o envio que os resolveu.
     */
    public Map<String, Object> listarAlertas(int resolvidos) throws SQLException {
        String sql = "SELECT a.id, a.envio_id, a.fonte, a.dataset, cat.nome, a.tipo, a.gravidade, a.motivo, a.ocorrencias, "
                + "a.criado_em, a.ultima_ocorrencia_em, a.estado, a.resolvido_em, a.resolvido_por, a.escalado, cl.selo, "
                + "cl.pontuacao, (SELECT v.destinatario FROM avisos v WHERE v.alerta_id = a.id AND v.canal = 'email' "
                + "ORDER BY v.id LIMIT 1) FROM alertas a LEFT JOIN catalogo cat ON cat.dataset = a.dataset "
                + "LEFT JOIN classificacoes cl ON cl.envio_id = a.resolvido_por WHERE a.estado = ? "
                + "ORDER BY %s LIMIT ?";
        Map<String, Object> out = new LinkedHashMap<>();
        try (Connection c = ligar()) {
            for (String estado : List.of("aberto", "resolvido")) {
                List<Map<String, Object>> l = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement(String.format(sql,
                        "aberto".equals(estado) ? "a.criado_em" : "a.resolvido_em DESC"))) {
                    ps.setString(1, estado);
                    ps.setInt(2, "aberto".equals(estado) ? 500 : resolvidos);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", rs.getLong(1));
                            m.put("envio", rs.getString(2));
                            m.put("fonte", rs.getString(3));
                            m.put("dataset", rs.getString(4));
                            m.put("nomeDataset", rs.getString(5));
                            m.put("tipo", rs.getString(6));
                            m.put("gravidade", rs.getString(7));
                            m.put("motivo", rs.getString(8));
                            m.put("ocorrencias", rs.getInt(9));
                            m.put("criadoEm", String.valueOf(rs.getTimestamp(10).toInstant()));
                            m.put("ultimaEm", String.valueOf(rs.getTimestamp(11).toInstant()));
                            m.put("estado", rs.getString(12));
                            Timestamp r = rs.getTimestamp(13);
                            m.put("resolvidoEm", r == null ? null : String.valueOf(r.toInstant()));
                            m.put("resolvidoPor", rs.getString(14));
                            m.put("escalado", rs.getBoolean(15));
                            m.put("seloResolucao", rs.getString(16));
                            m.put("pontuacaoResolucao", rs.getObject(17) == null ? null : rs.getInt(17));
                            m.put("email", rs.getString(18));
                            l.add(m);
                        }
                    }
                }
                out.put("aberto".equals(estado) ? "abertos" : "resolvidos", l);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- {UC1.1.d} Catálogo de datasets

    /** Selo e pontuação atuais do dataset: ao contrário dos resultados, mudam com o tempo. */
    public void atualizarCatalogo(String dataset, String envioId, Classificacao cl) throws SQLException {
        // o dataset já existe no catálogo: a receção só aceita envios de datasets registados
        String sql = "UPDATE catalogo SET ultimo_envio = ?, selo = ?, pontuacao = ?, indicacao_nap = ?, atualizado_em = now() "
                + "WHERE dataset = ? AND (ultimo_envio IS NULL "
                // uma mensagem repetida de um envio antigo não apaga o selo de um envio mais recente
                + "OR (SELECT recebido_em FROM envios WHERE id = ?) >= (SELECT recebido_em FROM envios WHERE id = catalogo.ultimo_envio))";
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, envioId);
            ps.setString(2, cl.selo().name());
            ps.setInt(3, cl.pontuacao());
            ps.setBoolean(4, cl.indicacaoNap());
            ps.setString(5, dataset);
            ps.setString(6, envioId);
            ps.executeUpdate();
        }
    }

    /** RN07: a licença do dataset, nos metadados do Catálogo de datasets. Vazio se não estiver definida. */
    public Optional<String> licencaDoDataset(String dataset) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "SELECT licenca FROM catalogo WHERE dataset = ?")) {
            ps.setString(1, dataset);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                String l = rs.getString(1);
                return l == null || l.isBlank() ? Optional.empty() : Optional.of(l);
            }
        }
    }

    // ---------------------------------------------------------------- {UC5.1.d} Registo de alertas

    /**
     * UC5.1 Gerar alerta. Devolve o identificador do alerta novo, que tem de ser notificado (UC5.2), ou vazio se
     * não há nada a notificar:
     * <ul>
     *   <li>a mesma mensagem chegou outra vez (este envio já deu origem a um alerta deste tipo): nada muda;</li>
     *   <li>já existe um alerta aberto para o mesmo problema do mesmo dataset, aberto há menos de 24 horas: a
     *   ocorrência é acrescentada a esse alerta, sem nova notificação (UC5.1, fluxo 2a).</li>
     * </ul>
     *
     * @param chave o que identifica "o mesmo problema" (o tipo e, numa rejeição, o motivo)
     */
    public Optional<Long> registarAlerta(String envioId, String fonte, String dataset, String tipo, String gravidade,
                                         String chave, String motivo, String recebidoEm) throws SQLException {
        try (Connection c = ligar()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT 1 FROM ocorrencias_alerta WHERE envio_id = ? AND tipo = ?")) {
                    ps.setString(1, envioId);
                    ps.setString(2, tipo);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            c.rollback();
                            return Optional.empty(); // mensagem repetida
                        }
                    }
                }
                Long existente = null;
                try (PreparedStatement ps = c.prepareStatement("SELECT id FROM alertas WHERE dataset = ? AND chave = ? "
                        + "AND estado = 'aberto' AND criado_em > now() - interval '24 hours' ORDER BY id DESC LIMIT 1 "
                        + "FOR UPDATE")) {
                    ps.setString(1, dataset);
                    ps.setString(2, chave);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            existente = rs.getLong(1);
                        }
                    }
                }
                long id;
                if (existente != null) {
                    id = existente;
                    try (PreparedStatement ps = c.prepareStatement("UPDATE alertas SET ocorrencias = ocorrencias + 1, "
                            + "ultima_ocorrencia_em = now(), envio_recebido_em = GREATEST(envio_recebido_em, "
                            + "?::timestamptz) WHERE id = ?")) {
                        ps.setString(1, recebidoEm);
                        ps.setLong(2, id);
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = c.prepareStatement("INSERT INTO alertas (envio_id, fonte, dataset, tipo, "
                            + "gravidade, chave, motivo, envio_recebido_em) VALUES (?, ?, ?, ?, ?, ?, ?, ?::timestamptz)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        ps.setString(1, envioId);
                        ps.setString(2, fonte);
                        ps.setString(3, dataset);
                        ps.setString(4, tipo);
                        ps.setString(5, gravidade);
                        ps.setString(6, chave);
                        ps.setString(7, motivo);
                        ps.setString(8, recebidoEm);
                        ps.executeUpdate();
                        try (ResultSet rs = ps.getGeneratedKeys()) {
                            rs.next();
                            id = rs.getLong(1);
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO ocorrencias_alerta (alerta_id, envio_id, tipo) VALUES (?, ?, ?)")) {
                    ps.setLong(1, id);
                    ps.setString(2, envioId);
                    ps.setString(3, tipo);
                    ps.executeUpdate();
                }
                c.commit();
                return existente == null ? Optional.of(id) : Optional.empty();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /**
     * UC5.2: regista o email (simulado) e a entrada na Caixa de avisos de um alerta, numa só transação. Devolve
     * falso se o alerta já tinha avisos (mensagem alertaAberto repetida): a F7 é idempotente pelo alerta.
     */
    public boolean registarAvisos(long alertaId, String destinatario, String fonte, String texto) throws SQLException {
        try (Connection c = ligar()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM alertas WHERE id = ? FOR UPDATE")) {
                    ps.setLong(1, alertaId);
                    ps.executeQuery().close();
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM avisos WHERE alerta_id = ?")) {
                    ps.setLong(1, alertaId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            c.rollback();
                            return false;
                        }
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO avisos (alerta_id, destinatario, canal, texto) VALUES (?, ?, ?, ?)")) {
                    ps.setLong(1, alertaId);
                    ps.setString(2, destinatario);
                    ps.setString(3, "email");
                    ps.setString(4, texto);
                    ps.addBatch();
                    ps.setLong(1, alertaId);
                    ps.setString(2, fonte);
                    ps.setString(3, "caixa-de-avisos");
                    ps.setString(4, texto);
                    ps.addBatch();
                    ps.executeBatch();
                }
                c.commit();
                return true;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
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
                    + "atualidade, consistencia, conformidade, versao_regras, regularidade, indicacao_nap, media "
                    + "FROM classificacoes WHERE envio_id = ?")) {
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
                        dims.put("regularidade", rs.getInt(10));
                        cl.put("porDimensao", dims);
                        cl.put("versaoRegras", rs.getString(9));
                        cl.put("indicacaoNap", rs.getBoolean(11));
                        cl.put("media", rs.getObject(12) == null ? null : rs.getInt(12));
                        // os valores da versão das regras usada, para o relatório explicar a pontuação (UC6.1)
                        cl.put("regras", regrasParaMapa(regras(rs.getString(9))));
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
            r.put("percurso", percurso(c, id));
            return Optional.of(r);
        }
    }

    // ---------------------------------------------------------------- listas para a interface web

    /** Últimos envios, com o selo e a pontuação (UC6.2 Consultar histórico de envios). */
    public List<Map<String, Object>> listarEnvios(int limite) throws SQLException {
        String sql = "SELECT e.id, e.fonte, e.dataset, e.formato, e.nome_ficheiro, e.tamanho, e.estado, e.recebido_em, "
                + "e.atualizado_em, c.bloqueante, c.pontuacao, c.selo, v.falhas, c.indicacao_nap, e.numero FROM envios e "
                + "LEFT JOIN classificacoes c ON c.envio_id = e.id LEFT JOIN validacoes v ON v.envio_id = e.id "
                + "ORDER BY e.numero DESC LIMIT ?";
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
                    m.put("indicacaoNap", rs.getObject(14) == null ? null : rs.getBoolean(14));
                    m.put("numero", rs.getLong(15));
                    out.add(m);
                }
            }
        }
        return out;
    }

    /**
     * Números curtos dos envios (#1, #2, …) a partir de um número, para a interface mostrar sempre o mesmo número para
     * o mesmo envio, em todos os ecrãs. Cada elemento é [id, número].
     */
    public List<List<Object>> numerosDosEnvios(long depoisDe) throws SQLException {
        List<List<Object>> out = new ArrayList<>();
        try (Connection c = ligar();
             PreparedStatement ps = c.prepareStatement("SELECT id, numero FROM envios WHERE numero > ? ORDER BY numero")) {
            ps.setLong(1, depoisDe);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(List.of(rs.getString(1), rs.getLong(2)));
                }
            }
        }
        return out;
    }

    /** Totais de todos os envios, por estado, e a pontuação média dos classificados (indicadores do painel). */
    public Map<String, Object> resumoDosEnvios() throws SQLException {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> porEstado = new LinkedHashMap<>();
        long total = 0;
        try (Connection c = ligar(); Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT estado, count(*) FROM envios GROUP BY estado")) {
                while (rs.next()) {
                    porEstado.put(rs.getString(1), rs.getLong(2));
                    total += rs.getLong(2);
                }
            }
            try (ResultSet rs = st.executeQuery("SELECT round(avg(pontuacao)) FROM classificacoes WHERE NOT bloqueante")) {
                rs.next();
                out.put("pontuacaoMedia", rs.getObject(1) == null ? null : rs.getInt(1));
            }
        }
        out.put("total", total);
        out.put("porEstado", porEstado);
        return out;
    }

    /** Selo e pontuação atuais de cada dataset ({UC1.1.d} Catálogo de datasets). */
    public List<Map<String, Object>> listarCatalogo() throws SQLException {
        String sql = "SELECT k.dataset, f.nome, k.selo, k.pontuacao, k.atualizado_em, k.ultimo_envio, k.licenca, "
                + "k.indicacao_nap, k.fonte, k.formato, k.nome FROM catalogo k JOIN fontes f ON f.id = k.fonte "
                + "WHERE k.selo IS NOT NULL ORDER BY k.fonte, k.dataset";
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
                m.put("licenca", rs.getString(7));
                m.put("indicacaoNap", rs.getBoolean(8));
                m.put("fonte", rs.getString(9));
                m.put("formato", rs.getString(10));
                m.put("nome", rs.getString(11));
                out.add(m);
            }
        }
        return out;
    }

    /**
     * UC4.3, UC6.2, UC7.2: a ficha de um dataset com os seus envios, do mais antigo para o mais recente (os últimos
     * {@code limite}), com o selo, a pontuação, a nota de cada dimensão e a versão das regras de cada um.
     * Vazio se o dataset não existir.
     */
    public Optional<Map<String, Object>> historicoDataset(String dataset, int limite) throws SQLException {
        Map<String, Object> r = new LinkedHashMap<>();
        try (Connection c = ligar()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT k.dataset, k.nome, k.fonte, f.nome, k.formato, k.selo, "
                    + "k.pontuacao, k.indicacao_nap, k.licenca FROM catalogo k JOIN fontes f ON f.id = k.fonte WHERE k.dataset = ?")) {
                ps.setString(1, dataset);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    r.put("dataset", rs.getString(1));
                    r.put("nome", rs.getString(2));
                    r.put("fonte", rs.getString(3));
                    r.put("operador", rs.getString(4));
                    r.put("formato", rs.getString(5));
                    r.put("selo", rs.getString(6));
                    r.put("pontuacao", rs.getObject(7) == null ? null : rs.getInt(7));
                    r.put("indicacaoNap", rs.getObject(8) == null ? null : rs.getBoolean(8));
                    r.put("licenca", rs.getString(9));
                }
            }
            List<Map<String, Object>> envios = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM (SELECT e.id, e.nome_ficheiro, e.estado, "
                    + "e.recebido_em, cl.bloqueante, cl.pontuacao, cl.media, cl.selo, coalesce(cl.versao_regras, v.versao_regras), "
                    + "v.falhas, cl.completude, cl.valores, cl.atualidade, cl.consistencia, cl.conformidade, cl.regularidade "
                    + "FROM envios e LEFT JOIN classificacoes cl ON cl.envio_id = e.id LEFT JOIN validacoes v ON v.envio_id = e.id "
                    + "WHERE e.dataset = ? ORDER BY e.recebido_em DESC LIMIT ?) x ORDER BY recebido_em")) {
                ps.setString(1, dataset);
                ps.setInt(2, limite);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", rs.getString(1));
                        m.put("ficheiro", rs.getString(2));
                        m.put("estado", rs.getString(3));
                        m.put("recebidoEm", String.valueOf(rs.getTimestamp(4).toInstant()));
                        m.put("rejeitado", rs.getObject(5) == null ? null : rs.getBoolean(5));
                        m.put("pontuacao", rs.getObject(6) == null ? null : rs.getInt(6));
                        m.put("media", rs.getObject(7) == null ? null : rs.getInt(7));
                        m.put("selo", rs.getString(8));
                        m.put("versaoRegras", rs.getString(9));
                        m.put("falhas", rs.getObject(10) == null ? null : rs.getInt(10));
                        if (rs.getObject(5) != null && !rs.getBoolean(5)) {
                            Map<String, Object> d = new LinkedHashMap<>();
                            String[] nomes = {"completude", "valores", "atualidade", "consistencia", "conformidade", "regularidade"};
                            for (int i = 0; i < nomes.length; i++) {
                                d.put(nomes[i], rs.getObject(11 + i) == null ? null : rs.getInt(11 + i));
                            }
                            m.put("porDimensao", d);
                        }
                        envios.add(m);
                    }
                }
            }
            r.put("envios", envios);
        }
        return Optional.of(r);
    }

    /** Os verticais do MAP (M1, Tabela 5), pela ordem do ecrã de autoridades. */
    public static final Map<String, String> VERTICAIS = new LinkedHashMap<>();

    static {
        VERTICAIS.put("TRANSPORTE", "Serviço público de transporte rodoviário");
        VERTICAIS.put("MOBILIDADE_ELETRICA", "Gestão de mobilidade elétrica");
        VERTICAIS.put("ESTACIONAMENTO", "Gestão do estacionamento");
        VERTICAIS.put("MOBILIDADE_SUAVE", "Gestão de mobilidade suave");
        VERTICAIS.put("MONITORIZACAO", "Monitorização de mobilidade urbana");
    }

    /**
     * UC4.2, UC9.1, UC9.2: indicadores de qualidade por autoridade (fonte) e por vertical, num período.
     * Por autoridade: a pontuação média dos seus datasets (selo atual), a % de envios sem falhas, os envios
     * rejeitados, o tempo médio de correção (de um envio rejeitado, Fraco ou Desatualizado até ao primeiro envio
     * Bom ou Aceitável do mesmo dataset) e a evolução da pontuação face ao período anterior.
     *
     * @param dias tamanho do período em dias; 0 para todo o histórico
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> indicadoresAutoridades(int dias) throws SQLException {
        Instant agora = Instant.now();
        Instant inicio = dias > 0 ? agora.minusSeconds(86_400L * dias) : null;
        Instant inicioAnterior = dias > 0 ? agora.minusSeconds(86_400L * dias * 2) : null;
        Map<String, Map<String, Object>> aut = new LinkedHashMap<>();
        List<Map<String, Object>> datasets = new ArrayList<>();
        record Env(String fonte, String dataset, Instant em, boolean rejeitado, Integer pontuacao, String selo, Integer falhas) {
        }
        List<Env> envios = new ArrayList<>();
        try (Connection c = ligar()) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                    "SELECT id, nome FROM fontes WHERE ativa ORDER BY id")) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("fonte", rs.getString(1));
                    m.put("nome", rs.getString(2));
                    m.put("datasets", new ArrayList<Map<String, Object>>());
                    aut.put(rs.getString(1), m);
                }
            }
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                    "SELECT dataset, fonte, nome, formato, vertical, selo, pontuacao FROM catalogo ORDER BY dataset")) {
                while (rs.next()) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("dataset", rs.getString(1));
                    d.put("fonte", rs.getString(2));
                    d.put("nome", rs.getString(3));
                    d.put("formato", rs.getString(4));
                    d.put("vertical", rs.getString(5));
                    d.put("selo", rs.getString(6));
                    d.put("pontuacao", rs.getObject(7) == null ? null : rs.getInt(7));
                    datasets.add(d);
                    Map<String, Object> a = aut.get(rs.getString(2));
                    if (a != null) {
                        ((List<Map<String, Object>>) a.get("datasets")).add(d);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT e.fonte, e.dataset, e.recebido_em, cl.bloqueante, "
                    + "cl.pontuacao, cl.selo, v.falhas FROM envios e LEFT JOIN classificacoes cl ON cl.envio_id = e.id "
                    + "LEFT JOIN validacoes v ON v.envio_id = e.id WHERE e.recebido_em >= ? ORDER BY e.recebido_em")) {
                ps.setTimestamp(1, Timestamp.from(inicioAnterior == null ? Instant.EPOCH : inicioAnterior));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        envios.add(new Env(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant(),
                                rs.getObject(4) != null && rs.getBoolean(4), rs.getObject(5) == null ? null : rs.getInt(5),
                                rs.getString(6), rs.getObject(7) == null ? null : rs.getInt(7)));
                    }
                }
            }
        }
        int totEnvios = 0;
        int totSemFalhas = 0;
        for (Map<String, Object> a : aut.values()) {
            String fonte = (String) a.get("fonte");
            List<Env> atuais = envios.stream().filter(e -> e.fonte().equals(fonte) && (inicio == null || !e.em().isBefore(inicio))).toList();
            List<Env> anteriores = envios.stream().filter(e -> e.fonte().equals(fonte) && inicio != null && e.em().isBefore(inicio)).toList();
            int semFalhas = (int) atuais.stream().filter(e -> !e.rejeitado() && e.falhas() != null && e.falhas() == 0).count();
            a.put("envios", atuais.size());
            a.put("semFalhas", semFalhas);
            a.put("percentagemSemFalhas", atuais.isEmpty() ? null : Math.round(100.0 * semFalhas / atuais.size()));
            a.put("rejeitados", atuais.stream().filter(Env::rejeitado).count());
            totEnvios += atuais.size();
            totSemFalhas += semFalhas;
            // pontuação média dos datasets (selo atual): a ordem da classificação (UC9.1)
            List<Integer> pts = ((List<Map<String, Object>>) a.get("datasets")).stream()
                    .map(d -> (Integer) d.get("pontuacao")).filter(Objects::nonNull).toList();
            a.put("pontuacaoMedia", pts.isEmpty() ? null : (int) Math.round(pts.stream().mapToInt(Integer::intValue).average().orElse(0)));
            // evolução: pontuação média dos envios classificados neste período e no anterior
            Double agoraMedia = mediaPontuacao(atuais.stream().filter(e -> !e.rejeitado()).map(Env::pontuacao).toList());
            Double antes = mediaPontuacao(anteriores.stream().filter(e -> !e.rejeitado()).map(Env::pontuacao).toList());
            a.put("evolucao", agoraMedia == null || antes == null ? null : (int) Math.round(agoraMedia - antes));
            // tempo de correção: de um envio mau até ao primeiro envio bom do mesmo dataset
            List<Long> correcoes = new ArrayList<>();
            int porCorrigir = 0;
            for (String ds : atuais.stream().map(Env::dataset).distinct().toList()) {
                Instant mau = null;
                for (Env e : atuais.stream().filter(x -> x.dataset().equals(ds)).toList()) {
                    boolean bom = !e.rejeitado() && ("BOM".equals(e.selo()) || "ACEITAVEL".equals(e.selo()));
                    boolean mal = e.rejeitado() || "FRACO".equals(e.selo()) || "DESATUALIZADO".equals(e.selo());
                    if (mal && mau == null) {
                        mau = e.em();
                    } else if (bom && mau != null) {
                        correcoes.add(e.em().getEpochSecond() - mau.getEpochSecond());
                        mau = null;
                    }
                }
                if (mau != null) {
                    porCorrigir++; // datasets com um problema ainda sem envio bom a seguir
                }
            }
            a.put("tempoCorrecaoSegundos", correcoes.isEmpty() ? null
                    : Math.round(correcoes.stream().mapToLong(Long::longValue).average().orElse(0)));
            a.put("porCorrigir", porCorrigir);
        }
        List<Map<String, Object>> lista = new ArrayList<>(aut.values());
        lista.sort((x, y) -> {
            Integer px = (Integer) x.get("pontuacaoMedia");
            Integer py = (Integer) y.get("pontuacaoMedia");
            if (px == null || py == null) {
                return px == null ? (py == null ? 0 : 1) : -1;
            }
            return py - px;
        });
        // por vertical (UC9.2): a pontuação de cada autoridade em cada vertical, ou sem dados publicados
        List<Map<String, Object>> verticais = new ArrayList<>();
        for (Map.Entry<String, String> v : VERTICAIS.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("vertical", v.getKey());
            m.put("nome", v.getValue());
            Map<String, Object> porFonte = new LinkedHashMap<>();
            List<Integer> pts = new ArrayList<>();
            for (Map<String, Object> a : lista) {
                List<Map<String, Object>> ds = ((List<Map<String, Object>>) a.get("datasets")).stream()
                        .filter(d -> v.getKey().equals(d.get("vertical")) && d.get("pontuacao") != null).toList();
                if (!ds.isEmpty()) {
                    int p = (int) Math.round(ds.stream().mapToInt(d -> (Integer) d.get("pontuacao")).average().orElse(0));
                    // o selo da célula é o pior selo dos datasets da autoridade nesse vertical
                    String selo = ds.stream().map(d -> (String) d.get("selo"))
                            .max(Comparator.comparingInt(BaseDados::gravidadeSelo)).orElse(null);
                    Map<String, Object> cel = new LinkedHashMap<>();
                    cel.put("pontuacao", p);
                    cel.put("selo", selo);
                    cel.put("datasets", ds.size());
                    porFonte.put((String) a.get("fonte"), cel);
                    pts.add(p);
                }
            }
            m.put("autoridades", porFonte);
            m.put("pontuacaoMedia", pts.isEmpty() ? null : (int) Math.round(pts.stream().mapToInt(Integer::intValue).average().orElse(0)));
            verticais.add(m);
        }
        List<Integer> todas = datasets.stream().map(d -> (Integer) d.get("pontuacao")).filter(Objects::nonNull).toList();
        Map<String, Object> regiao = new LinkedHashMap<>();
        regiao.put("pontuacaoMedia", todas.isEmpty() ? null : (int) Math.round(todas.stream().mapToInt(Integer::intValue).average().orElse(0)));
        regiao.put("datasets", datasets.size());
        regiao.put("datasetsComSelo", todas.size());
        regiao.put("datasetsBom", datasets.stream().filter(d -> "BOM".equals(d.get("selo"))).count());
        regiao.put("indicadosNap", datasets.stream().filter(d -> "BOM".equals(d.get("selo")) || "ACEITAVEL".equals(d.get("selo"))).count());
        regiao.put("autoridades", lista.size());
        regiao.put("envios", totEnvios);
        regiao.put("semFalhas", totSemFalhas);
        regiao.put("atencao", datasets.stream().filter(d -> "FRACO".equals(d.get("selo")) || "DESATUALIZADO".equals(d.get("selo")))
                .map(d -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("dataset", d.get("dataset"));
                    m.put("nome", d.get("nome"));
                    m.put("selo", d.get("selo"));
                    return m;
                }).toList());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("dias", dias);
        r.put("regiao", regiao);
        r.put("autoridades", lista);
        r.put("verticais", verticais);
        // como no portal do MAP, há datasets sem vertical associado (M1, Tabela 5)
        r.put("semVertical", datasets.stream().filter(d -> d.get("vertical") == null).map(d -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dataset", d.get("dataset"));
            m.put("nome", d.get("nome"));
            m.put("fonte", d.get("fonte"));
            m.put("selo", d.get("selo"));
            m.put("pontuacao", d.get("pontuacao"));
            return m;
        }).toList());
        return r;
    }

    /**
     * UC8.1 Gerar relatório: a qualidade dos dados de um operador num período, para a fiscalização do contrato.
     * Junta a pontuação e a sua evolução, os envios rejeitados, as falhas de transmissão (tentativas recusadas na
     * receção), as falhas mais frequentes, os alertas e os tempos de correção. Vazio se a fonte não existir.
     * Sem envios no período (fluxo 2a), {@code semDados} fica verdadeiro e o relatório diz isso mesmo.
     *
     * @param dias tamanho do período em dias; 0 para todo o histórico
     */
    @SuppressWarnings("unchecked")
    public Optional<Map<String, Object>> relatorioAutoridade(String fonte, int dias) throws SQLException {
        Map<String, Object> ind = indicadoresAutoridades(dias);
        Map<String, Object> aut = ((List<Map<String, Object>>) ind.get("autoridades")).stream()
                .filter(a -> fonte.equals(a.get("fonte"))).findFirst().orElse(null);
        if (aut == null) {
            return Optional.empty();
        }
        Instant fim = Instant.now();
        Instant inicio = dias > 0 ? fim.minusSeconds(86_400L * dias) : Instant.EPOCH;
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("fonte", fonte);
        r.put("nome", aut.get("nome"));
        r.put("contacto", contactoDaFonte(fonte).orElse(null));
        r.put("dias", dias);
        r.put("inicio", dias > 0 ? String.valueOf(inicio) : null);
        r.put("fim", String.valueOf(fim));
        r.put("versaoRegras", regrasAtivas().versao());
        // resumo: os indicadores da autoridade no ecrã de autoridades, mais as tentativas recusadas e os alertas
        Map<String, Object> resumo = new LinkedHashMap<>();
        for (String k : List.of("envios", "semFalhas", "percentagemSemFalhas", "rejeitados", "pontuacaoMedia", "evolucao",
                "tempoCorrecaoSegundos", "porCorrigir")) {
            resumo.put(k, aut.get(k));
        }
        List<Map<String, Object>> dsAut = (List<Map<String, Object>>) aut.get("datasets");
        resumo.put("indicadosNap", dsAut.stream().filter(d -> "BOM".equals(d.get("selo")) || "ACEITAVEL".equals(d.get("selo"))).count());
        resumo.put("datasets", dsAut.size());
        // envios do período, por dataset (para a evolução e a lista de problemas)
        record Env(String id, String ficheiro, String dataset, Instant em, boolean rejeitado, Integer pontuacao, String selo) {
        }
        List<Env> envios = new ArrayList<>();
        List<Map<String, Object>> falhasFrequentes = new ArrayList<>();
        List<Map<String, Object>> recusadas = new ArrayList<>();
        List<Map<String, Object>> alertas = new ArrayList<>();
        Map<String, String> motivoPrincipal = new LinkedHashMap<>();
        try (Connection c = ligar()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT e.id, e.nome_ficheiro, e.dataset, e.recebido_em, "
                    + "cl.bloqueante, cl.pontuacao, cl.selo FROM envios e LEFT JOIN classificacoes cl ON cl.envio_id = e.id "
                    + "WHERE e.fonte = ? AND e.recebido_em >= ? ORDER BY e.recebido_em")) {
                ps.setString(1, fonte);
                ps.setTimestamp(2, Timestamp.from(inicio));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        envios.add(new Env(rs.getString(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(),
                                rs.getObject(5) != null && rs.getBoolean(5), rs.getObject(6) == null ? null : rs.getInt(6),
                                rs.getString(7)));
                    }
                }
            }
            // falhas mais frequentes: em quantos envios do período apareceu cada regra
            try (PreparedStatement ps = c.prepareStatement("SELECT r.regra, r.gravidade, r.dimensao, e.dataset, "
                    + "count(DISTINCT r.envio_id) FROM resultados r JOIN envios e ON e.id = r.envio_id "
                    + "WHERE e.fonte = ? AND e.recebido_em >= ? GROUP BY r.regra, r.gravidade, r.dimensao, e.dataset "
                    + "ORDER BY 5 DESC, CASE r.gravidade WHEN 'BLOQUEANTE' THEN 0 WHEN 'IMPORTANTE' THEN 1 ELSE 2 END, r.regra "
                    + "LIMIT 10")) {
                ps.setString(1, fonte);
                ps.setTimestamp(2, Timestamp.from(inicio));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("regra", rs.getString(1));
                        m.put("descricao", pt.uminho.mapq.avaliacao.CatalogoRegras.regra(rs.getString(1))
                                .map(pt.uminho.mapq.avaliacao.CatalogoRegras.Regra::descricao).orElse(null));
                        m.put("gravidade", rs.getString(2));
                        m.put("dimensao", rs.getString(3));
                        m.put("dataset", rs.getString(4));
                        m.put("envios", rs.getInt(5));
                        falhasFrequentes.add(m);
                    }
                }
            }
            // o motivo principal de cada envio: a falha mais grave (a primeira registada dessa gravidade)
            try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT ON (r.envio_id) r.envio_id, r.regra, r.mensagem "
                    + "FROM resultados r JOIN envios e ON e.id = r.envio_id WHERE e.fonte = ? AND e.recebido_em >= ? "
                    + "ORDER BY r.envio_id, CASE r.gravidade WHEN 'BLOQUEANTE' THEN 0 WHEN 'IMPORTANTE' THEN 1 ELSE 2 END, r.id")) {
                ps.setString(1, fonte);
                ps.setTimestamp(2, Timestamp.from(inicio));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        motivoPrincipal.put(rs.getString(1), rs.getString(2) + " " + rs.getString(3));
                    }
                }
            }
            // falhas de transmissão: ficheiros que a receção recusou (sem envio criado)
            try (PreparedStatement ps = c.prepareStatement("SELECT em, nome_ficheiro, codigo_http, motivo "
                    + "FROM tentativas_recusadas WHERE fonte = ? AND em >= ? ORDER BY em")) {
                ps.setString(1, fonte);
                ps.setTimestamp(2, Timestamp.from(inicio));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("em", String.valueOf(rs.getTimestamp(1).toInstant()));
                        m.put("ficheiro", rs.getString(2));
                        m.put("codigoHttp", rs.getInt(3));
                        m.put("motivo", rs.getString(4));
                        recusadas.add(m);
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT dataset, tipo, gravidade, motivo, ocorrencias, criado_em, "
                    + "ultima_ocorrencia_em, resolvido_em FROM alertas WHERE fonte = ? AND ultima_ocorrencia_em >= ? ORDER BY criado_em")) {
                ps.setString(1, fonte);
                ps.setTimestamp(2, Timestamp.from(inicio));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("dataset", rs.getString(1));
                        m.put("tipo", rs.getString(2));
                        m.put("gravidade", rs.getString(3));
                        m.put("motivo", rs.getString(4));
                        m.put("ocorrencias", rs.getInt(5));
                        m.put("criadoEm", String.valueOf(rs.getTimestamp(6).toInstant()));
                        Timestamp res = rs.getTimestamp(8);
                        m.put("resolvidoEm", res == null ? null : String.valueOf(res.toInstant()));
                        alertas.add(m);
                    }
                }
            }
        }
        // um envio Bom ou Aceitável do mesmo dataset, depois de um momento
        java.util.function.BiFunction<String, Instant, Env> corrigidoPor = (ds, depois) -> envios.stream()
                .filter(e -> e.dataset().equals(ds) && e.em().isAfter(depois) && !e.rejeitado()
                        && ("BOM".equals(e.selo()) || "ACEITAVEL".equals(e.selo())))
                .findFirst().orElse(null);
        List<Map<String, Object>> datasets = new ArrayList<>();
        for (Map<String, Object> d : dsAut) {
            String ds = (String) d.get("dataset");
            List<Env> doDs = envios.stream().filter(e -> e.dataset().equals(ds)).toList();
            Map<String, Object> m = new LinkedHashMap<>(d);
            m.put("envios", doDs.size());
            m.put("rejeitados", doDs.stream().filter(Env::rejeitado).count());
            m.put("evolucao", doDs.stream().filter(e -> !e.rejeitado() && e.pontuacao() != null).map(e -> {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("em", String.valueOf(e.em()));
                p.put("pontuacao", e.pontuacao());
                p.put("selo", e.selo());
                return p;
            }).toList());
            datasets.add(m);
        }
        List<Map<String, Object>> problemas = new ArrayList<>();
        for (Env e : envios) {
            if (e.rejeitado() || "FRACO".equals(e.selo()) || "DESATUALIZADO".equals(e.selo())) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", e.id());
                m.put("ficheiro", e.ficheiro());
                m.put("dataset", e.dataset());
                m.put("em", String.valueOf(e.em()));
                m.put("resultado", e.rejeitado() ? "REJEITADO" : e.selo());
                m.put("motivo", motivoPrincipal.get(e.id()));
                Env bom = corrigidoPor.apply(e.dataset(), e.em());
                m.put("corrigidoEm", bom == null ? null : String.valueOf(bom.em()));
                m.put("segundosAteCorrecao", bom == null ? null : bom.em().getEpochSecond() - e.em().getEpochSecond());
                problemas.add(m);
            }
        }
        // UC7.3: o estado de cada alerta é guardado quando chega o envio que o resolve
        long abertos = alertas.stream().filter(a -> a.get("resolvidoEm") == null).count();
        resumo.put("tentativasRecusadas", recusadas.size());
        resumo.put("alertas", alertas.size());
        resumo.put("alertasAbertos", abertos);
        r.put("semDados", envios.isEmpty());
        r.put("resumo", resumo);
        r.put("datasets", datasets);
        r.put("falhasFrequentes", falhasFrequentes);
        r.put("problemas", problemas);
        r.put("tentativasRecusadas", recusadas);
        r.put("alertas", alertas);
        return Optional.of(r);
    }

    /** UC8.1 (passo 4) e UC8.2 (passo 4): guarda o relatório gerado e devolve o seu número. */
    public long guardarRelatorio(String fonte, int dias, String versaoRegras, String conteudo) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement("INSERT INTO relatorios (fonte, dias, "
                + "versao_regras, conteudo) VALUES (?, ?, ?, ?) RETURNING id")) {
            ps.setString(1, fonte);
            ps.setInt(2, dias);
            ps.setString(3, versaoRegras);
            ps.setString(4, conteudo);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** UC8.2 Exportar relatório: regista a exportação (RFT03). Falso se o relatório não existir. */
    public boolean registarExportacao(long id, String formato) throws SQLException {
        try (Connection c = ligar(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO exportacoes_relatorio (relatorio_id, formato) SELECT id, ? FROM relatorios WHERE id = ?")) {
            ps.setString(1, formato);
            ps.setLong(2, id);
            return ps.executeUpdate() == 1;
        }
    }

    private static Double mediaPontuacao(List<Integer> pts) {
        List<Integer> l = pts.stream().filter(Objects::nonNull).toList();
        return l.isEmpty() ? null : l.stream().mapToInt(Integer::intValue).average().orElse(0);
    }

    private static int gravidadeSelo(String selo) {
        return selo == null ? -1 : switch (selo) {
            case "BOM" -> 0;
            case "ACEITAVEL" -> 1;
            case "FRACO" -> 2;
            case "DESATUALIZADO" -> 3;
            default -> 4;
        };
    }

    /** Fontes registadas e os seus datasets (um por formato), para o ecrã de submissão. */
    public List<Map<String, Object>> listarFontes() throws SQLException {
        Map<String, Map<String, Object>> porId = new LinkedHashMap<>();
        try (Connection c = ligar(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT f.id, f.nome, k.dataset, k.formato, k.nome, k.vertical FROM fontes f "
                     + "LEFT JOIN catalogo k ON k.fonte = f.id WHERE f.ativa ORDER BY f.nome, k.formato, k.nome")) {
            while (rs.next()) {
                Map<String, Object> m = porId.computeIfAbsent(rs.getString(1), id -> {
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("id", id);
                    f.put("datasets", new ArrayList<Map<String, Object>>());
                    return f;
                });
                m.put("nome", rs.getString(2));
                if (rs.getString(3) != null) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("dataset", rs.getString(3));
                    d.put("formato", rs.getString(4));
                    d.put("nome", rs.getString(5));
                    d.put("vertical", rs.getString(6) == null ? null : VERTICAIS.get(rs.getString(6)));
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> lista = (List<Map<String, Object>>) m.get("datasets");
                    lista.add(d);
                }
            }
        }
        return new ArrayList<>(porId.values());
    }

    /** Últimos avisos enviados aos publicadores. */
    public List<Map<String, Object>> listarAvisos(int limite) throws SQLException {
        String sql = "SELECT v.id, a.tipo, a.envio_id, a.dataset, v.destinatario, v.texto, v.enviado_em, a.gravidade, "
                + "a.ocorrencias FROM avisos v "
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
                    m.put("gravidade", rs.getString(8));
                    m.put("ocorrencias", rs.getInt(9));
                    out.add(m);
                }
            }
        }
        return out;
    }

    /**
     * O percurso completo de um envio pelos filtros, para o histórico do relatório (UC6.1): o que cada filtro
     * registou (receção F1, validação F3, classificação F4, alerta F6, aviso F7) e as mudanças de estado que não
     * repetem esses passos (a aguardar publicação, a aguardar metadados, publicado, rejeitado), por ordem de tempo.
     */
    private List<Map<String, Object>> percurso(Connection c, String id) throws SQLException {
        String sql = "SELECT em, tipo, a, b, x FROM ("
                + "SELECT e.recebido_em AS em, 'RECEBIDO' AS tipo, e.tamanho::text AS a, NULL AS b, NULL AS x, 1 AS o "
                + "FROM envios e WHERE e.id = ? "
                + "UNION ALL SELECT v.validado_em, 'VALIDADO', v.falhas::text, v.versao_regras, NULL, 2 "
                + "FROM validacoes v WHERE v.envio_id = ? "
                + "UNION ALL SELECT k.calculado_em, 'CLASSIFICADO', k.selo, k.pontuacao::text, "
                + "CASE WHEN k.bloqueante THEN 'rejeitado' WHEN k.indicacao_nap THEN 'nap' ELSE '' END, 3 "
                + "FROM classificacoes k WHERE k.envio_id = ? "
                + "UNION ALL SELECT a.criado_em, 'ALERTA', a.tipo, a.motivo, NULL, 4 FROM alertas a WHERE a.envio_id = ? "
                + "UNION ALL SELECT w.enviado_em, 'AVISO', w.canal, w.destinatario, NULL, 5 "
                + "FROM avisos w JOIN alertas a ON a.id = w.alerta_id WHERE a.envio_id = ? "
                + "UNION ALL SELECT t.em, 'ESTADO', t.para, t.motivo, NULL, 6 FROM transicoes t "
                + "WHERE t.envio_id = ? AND t.para NOT IN ('EM_VALIDACAO', 'PRONTO_A_PUBLICAR')"
                + ") p ORDER BY em, o";
        List<Map<String, Object>> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 1; i <= 6; i++) {
                ps.setString(i, id);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("em", String.valueOf(rs.getTimestamp(1).toInstant()));
                    m.put("tipo", rs.getString(2));
                    m.put("a", rs.getString(3));
                    m.put("b", rs.getString(4));
                    m.put("x", rs.getString(5));
                    if ("ESTADO".equals(rs.getString(2))) {
                        m.put("estado", EstadoEnvio.valueOf(rs.getString(3)).descricao());
                    }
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
