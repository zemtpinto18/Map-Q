-- MAP-Q (M3): objetos de dados do 4SRS na base de dados relacional.
-- Cada tabela indica o objeto de dados que realiza.

-- {UC12.3.d} Registo de fontes
CREATE TABLE fontes (
    id            TEXT PRIMARY KEY,
    nome          TEXT NOT NULL,
    dataset       TEXT NOT NULL,
    chave_sha256  TEXT NOT NULL,
    contacto      TEXT,
    ativa         BOOLEAN NOT NULL DEFAULT TRUE
);

-- {UC1.4.d} Arquivo de envios (os ficheiros ficam no armazenamento de objetos, DC4)
CREATE TABLE envios (
    id             TEXT PRIMARY KEY,
    fonte          TEXT NOT NULL REFERENCES fontes(id),
    dataset        TEXT NOT NULL,
    formato        TEXT NOT NULL,
    referencia     TEXT NOT NULL,
    nome_ficheiro  TEXT,
    tamanho        BIGINT,
    estado         TEXT NOT NULL,
    recebido_em    TIMESTAMPTZ NOT NULL,
    atualizado_em  TIMESTAMPTZ NOT NULL
);

-- histórico das mudanças de estado feitas pelo {UC1.4.c} Gestor do estado do envio (RFT03)
CREATE TABLE transicoes (
    id        BIGSERIAL PRIMARY KEY,
    envio_id  TEXT NOT NULL REFERENCES envios(id),
    de        TEXT,
    para      TEXT NOT NULL,
    em        TIMESTAMPTZ NOT NULL DEFAULT now(),
    motivo    TEXT
);

-- {UC11.1.d} Regras de qualidade (valores por omissão; versões novas criadas pelo UC11.x)
CREATE TABLE regras_qualidade (
    versao                    TEXT PRIMARY KEY,
    ativa                     BOOLEAN NOT NULL,
    criada_em                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    dias_aviso_expiracao      INT NOT NULL,
    limiar_bom                INT NOT NULL,
    limiar_aceitavel          INT NOT NULL,
    penalizacao_erro          INT NOT NULL,
    penalizacao_aviso         INT NOT NULL,
    peso_completude           NUMERIC NOT NULL,
    peso_valores              NUMERIC NOT NULL,
    peso_atualidade           NUMERIC NOT NULL,
    peso_consistencia         NUMERIC NOT NULL,
    peso_conformidade         NUMERIC NOT NULL,
    max_ocorrencias_por_regra INT NOT NULL
);

-- {UC2.1.d} Resultados de qualidade: só se acrescentam linhas, nunca se alteram (DC8)
CREATE TABLE validacoes (
    envio_id       TEXT PRIMARY KEY REFERENCES envios(id),
    versao_regras  TEXT NOT NULL,
    falhas         INT NOT NULL,
    validado_em    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE resultados (
    id             BIGSERIAL PRIMARY KEY,
    envio_id       TEXT NOT NULL REFERENCES envios(id),
    versao_regras  TEXT NOT NULL,
    dimensao       TEXT NOT NULL,
    regra          TEXT NOT NULL,
    gravidade      TEXT NOT NULL,
    ficheiro       TEXT,
    linha          INT,
    mensagem       TEXT,
    registado_em   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX resultados_envio ON resultados (envio_id);

CREATE TABLE classificacoes (
    envio_id       TEXT PRIMARY KEY REFERENCES envios(id),
    versao_regras  TEXT NOT NULL,
    bloqueante     BOOLEAN NOT NULL,
    pontuacao      INT NOT NULL,
    selo           TEXT,
    completude     INT, valores INT, atualidade INT, consistencia INT, conformidade INT,
    calculado_em   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- DC8 aplicado pela própria base de dados: os resultados não podem ser alterados nem apagados
CREATE FUNCTION proibir_alteracao() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Os resultados de qualidade não podem ser alterados (DC8)';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER resultados_imutaveis BEFORE UPDATE OR DELETE ON resultados
    FOR EACH ROW EXECUTE FUNCTION proibir_alteracao();
CREATE TRIGGER classificacoes_imutaveis BEFORE UPDATE OR DELETE ON classificacoes
    FOR EACH ROW EXECUTE FUNCTION proibir_alteracao();

-- {UC1.1.d} Catálogo de datasets: selo e pontuação atuais (mudam com o tempo)
CREATE TABLE catalogo (
    dataset        TEXT PRIMARY KEY,
    ultimo_envio   TEXT REFERENCES envios(id),
    selo           TEXT,
    pontuacao      INT,
    atualizado_em  TIMESTAMPTZ NOT NULL
);

-- {UC5.1.d} Registo de alertas
CREATE TABLE alertas (
    id         BIGSERIAL PRIMARY KEY,
    envio_id   TEXT,
    fonte      TEXT,
    dataset    TEXT,
    tipo       TEXT NOT NULL,
    motivo     TEXT,
    estado     TEXT NOT NULL DEFAULT 'aberto',
    criado_em  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- avisos enviados pelo {UC5.2.c} Notificador (email simulado e Caixa de avisos)
CREATE TABLE avisos (
    id            BIGSERIAL PRIMARY KEY,
    alerta_id     BIGINT REFERENCES alertas(id),
    destinatario  TEXT,
    canal         TEXT NOT NULL,
    texto         TEXT,
    enviado_em    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ------------------------------------------------------------------ dados de demonstração
INSERT INTO regras_qualidade VALUES
    ('2026.1', TRUE, now(), 7, 85, 60, 25, 5, 0.2, 0.2, 0.2, 0.2, 0.2, 50);

-- as chaves são guardadas só como resumo SHA-256
INSERT INTO fontes (id, nome, dataset, chave_sha256, contacto) VALUES
    ('tub',  'Transportes Urbanos de Braga',      'tub-gtfs',  encode(sha256('demo-tub'::bytea), 'hex'),  'dados@tub.exemplo.pt'),
    ('avic', 'AVIC — Transportes de Viana',       'avic-gtfs', encode(sha256('demo-avic'::bytea), 'hex'), 'gtfs@avic.exemplo.pt'),
    ('cmb',  'Câmara Municipal de Braga (dados)', 'cmb-paragens', encode(sha256('demo-cmb'::bytea), 'hex'), 'sig@cmb.exemplo.pt');
