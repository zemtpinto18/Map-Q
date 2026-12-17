-- MAP-Q (M3): objetos de dados do 4SRS na base de dados relacional.
-- Cada tabela indica o objeto de dados que realiza.

-- {UC12.3.d} Registo de fontes
CREATE TABLE fontes (
    id            TEXT PRIMARY KEY,
    nome          TEXT NOT NULL,
    chave_sha256  TEXT NOT NULL,
    contacto      TEXT,
    ativa         BOOLEAN NOT NULL DEFAULT TRUE
);

-- {UC1.4.d} Arquivo de envios (os ficheiros ficam no armazenamento de objetos, DC4)
CREATE TABLE envios (
    id             TEXT PRIMARY KEY,
    numero         BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,   -- n.º curto do envio (#1, #2, …), pela ordem de chegada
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

-- {UC11.1.d} Regras de qualidade (valores por omissão; versões novas criadas pelo Gestor do Pentágono no
-- ecrã de configuração, UC11.2 e UC11.3). Nunca se alteram: cada mudança é uma versão nova (RFT04).
-- O selo segue as RN01 a RN05 e não depende destes valores; eles servem a pontuação (RN11) e os prazos.
CREATE TABLE regras_qualidade (
    versao                    TEXT PRIMARY KEY,
    ativa                     BOOLEAN NOT NULL,
    criada_em                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    criada_por                TEXT,              -- RFT03: quem criou a versão (nulo: valores por omissão)
    descricao                 TEXT,              -- motivo da mudança
    dias_aviso_expiracao      INT NOT NULL,      -- RN10
    dias_regularidade         INT NOT NULL,      -- RN08
    intervalos_regularidade   INT NOT NULL,      -- quantos intervalos entre envios entram na regularidade
    penalizacao_importante    INT NOT NULL,
    penalizacao_aviso         INT NOT NULL,
    peso_completude           NUMERIC NOT NULL,  -- RN11: seis dimensões
    peso_valores              NUMERIC NOT NULL,
    peso_atualidade           NUMERIC NOT NULL,
    peso_consistencia         NUMERIC NOT NULL,
    peso_conformidade         NUMERIC NOT NULL,
    peso_regularidade         NUMERIC NOT NULL,
    minimo_bom                INT NOT NULL,      -- faixas de pontos de cada selo (RN11 revista no M3)
    minimo_aceitavel          INT NOT NULL,
    minimo_fraco              INT NOT NULL,
    minimo_desatualizado      INT NOT NULL,
    max_ocorrencias_por_regra INT NOT NULL,
    regras_desligadas         TEXT NOT NULL DEFAULT ''  -- UC11.4: códigos das regras desligadas, separados por vírgulas
);

-- {UC11.0} gestores do Pentágono com perfil de configuração (RFT01, RFT02); a chave guarda-se como resumo SHA-256
CREATE TABLE gestores (
    id            TEXT PRIMARY KEY,
    nome          TEXT NOT NULL,
    chave_sha256  TEXT NOT NULL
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
    pontuacao      INT NOT NULL,                   -- dentro da faixa do selo (RN11)
    media          INT,                            -- média ponderada das seis dimensões
    selo           TEXT,
    indicacao_nap  BOOLEAN NOT NULL DEFAULT FALSE,  -- RN06
    completude     INT, valores INT, atualidade INT, consistencia INT, conformidade INT, regularidade INT,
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

-- {UC1.1.d} Catálogo de datasets: a ficha de cada dataset (fonte, formato, nome, licença) e o selo e a pontuação
-- atuais, que mudam com o tempo (escritos só pelo Classificador, F4).
-- Uma fonte pode ter vários datasets, também do mesmo formato: o publicador escolhe o dataset (X-Dataset) e a receção
-- recusa o ficheiro se o formato não for o do dataset. Sem escolha, vale o único dataset da fonte nesse formato.
CREATE TABLE catalogo (
    dataset        TEXT PRIMARY KEY,
    fonte          TEXT NOT NULL REFERENCES fontes(id),
    formato        TEXT NOT NULL,                 -- GTFS, GEOJSON, CSV ou KML
    nome           TEXT,
    licenca        TEXT,                          -- RN07: sem licença, a conformidade tem uma falha Importante
    vertical       TEXT,                          -- área temática do MAP (M1, Tabela 5), para os indicadores por vertical (UC4.2, UC9.2)
    ultimo_envio   TEXT REFERENCES envios(id),
    selo           TEXT,
    pontuacao      INT,
    indicacao_nap  BOOLEAN,
    atualizado_em  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- {UC5.1.d} Registo de alertas. Um alerta aberto junta as ocorrências do mesmo problema (UC5.1, fluxo 2a)
CREATE TABLE alertas (
    id                   BIGSERIAL PRIMARY KEY,
    envio_id             TEXT,                    -- envio que abriu o alerta
    fonte                TEXT,
    dataset              TEXT,
    tipo                 TEXT NOT NULL,           -- ENVIO_REJEITADO, SELO_FRACO, SELO_DESATUALIZADO, VALIDADE_A_EXPIRAR, PUBLICACAO_CANCELADA
    gravidade            TEXT,
    chave                TEXT NOT NULL,           -- identifica "o mesmo problema"
    motivo               TEXT,
    estado               TEXT NOT NULL DEFAULT 'aberto',   -- aberto ou resolvido (UC7.3)
    ocorrencias          INT NOT NULL DEFAULT 1,
    criado_em            TIMESTAMPTZ NOT NULL DEFAULT now(),
    ultima_ocorrencia_em TIMESTAMPTZ NOT NULL DEFAULT now(),
    resolvido_em         TIMESTAMPTZ,             -- quando chegou o envio que resolveu o problema
    resolvido_por        TEXT,                    -- esse envio (Bom ou Aceitável; na RN10, com a validade em dia)
    envio_recebido_em    TIMESTAMPTZ,             -- receção do envio mais recente do alerta (vem na mensagem falhaDeQualidade)
    escalado             BOOLEAN NOT NULL DEFAULT FALSE  -- UC5.3 (escalamento), fora deste cenário
);
CREATE INDEX alertas_abertos ON alertas (dataset, chave) WHERE estado = 'aberto';

-- cada envio que deu origem a um alerta (garante que uma mensagem repetida não conta duas vezes)
CREATE TABLE ocorrencias_alerta (
    alerta_id  BIGINT NOT NULL REFERENCES alertas(id),
    envio_id   TEXT NOT NULL,
    tipo       TEXT NOT NULL,
    em         TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (envio_id, tipo)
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

-- tentativas de envio recusadas pela receção (RFT03: "todas as tentativas ficam registadas"; UC1.2 2a, UC1.3 2a)
CREATE TABLE tentativas_recusadas (
    id             BIGSERIAL PRIMARY KEY,
    fonte          TEXT,
    nome_ficheiro  TEXT,
    tamanho        BIGINT,
    codigo_http    INT NOT NULL,
    motivo         TEXT,
    em             TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ------------------------------------------------------------------ dados de demonstração
INSERT INTO regras_qualidade VALUES
    ('2026.3', TRUE, now(), NULL, 'Valores por omissão do M1 (RN08, RN10, RN11) e faixas do M3', 7, 30, 6, 25, 5,
     1.0/6, 1.0/6, 1.0/6, 1.0/6, 1.0/6, 1.0/6, 90, 70, 40, 20, 50, '');

INSERT INTO gestores (id, nome, chave_sha256) VALUES
    ('pentagono', 'Gestor do Pentágono Urbano', encode(sha256('demo-gestor'::bytea), 'hex'));

-- as chaves são guardadas só como resumo SHA-256
-- fontes: as seis organizações que publicam no Minho Access Point (minhoaccesspoint.eu); os contactos são fictícios
INSERT INTO fontes (id, nome, chave_sha256, contacto) VALUES
    ('cm-braga',     'Câmara Municipal de Braga',                    encode(sha256('demo-cm-braga'::bytea), 'hex'),     'dados@cm-braga.exemplo.pt'),
    ('cm-guimaraes', 'Câmara Municipal de Guimarães',                encode(sha256('demo-cm-guimaraes'::bytea), 'hex'), 'dados@cm-guimaraes.exemplo.pt'),
    ('cm-barcelos',  'Câmara Municipal de Barcelos',                 encode(sha256('demo-cm-barcelos'::bytea), 'hex'),  'dados@cm-barcelos.exemplo.pt'),
    ('cm-famalicao', 'Câmara Municipal de Vila Nova de Famalicão',   encode(sha256('demo-cm-famalicao'::bytea), 'hex'), 'dados@cm-famalicao.exemplo.pt'),
    ('cim-ave',      'CIM do Ave',                                   encode(sha256('demo-cim-ave'::bytea), 'hex'),      'dados@cim-ave.exemplo.pt'),
    ('cim-cavado',   'CIM do Cávado',                                encode(sha256('demo-cim-cavado'::bytea), 'hex'),   'dados@cim-cavado.exemplo.pt');

-- datasets de cada fonte (registados com a fonte, {UC12.3.d}): alguns dos que estas organizações publicam no MAP,
-- cada um num formato; as ciclovias de Famalicão não têm licença (caso real da RN07)
-- A rede da CIM do Cávado está dividida em dois lotes de concessão, com operadores e ficheiros GTFS próprios: dois
-- datasets do mesmo formato na mesma fonte (o publicador escolhe o dataset, X-Dataset).
-- Licenças: são as do portal MAP, confirmadas com os dados reais (as ciclovias de Famalicão não têm licença no
-- portal, o caso real da RN07). Só a dos pontos de carregamento de Braga é um valor da demonstração: o ficheiro
-- KML do portal não se conseguiu descarregar.
INSERT INTO catalogo (dataset, fonte, formato, nome, licenca, vertical) VALUES
    ('braga-rede-tp',         'cm-braga',     'GTFS',    'Rede de Transporte Público de Braga',         'CC-BY', 'TRANSPORTE'),
    ('braga-carregamento',    'cm-braga',     'KML',     'Pontos de Carregamento Elétrico de Braga',    'CC-BY-4.0', 'MOBILIDADE_ELETRICA'),
    ('braga-estacionamento',  'cm-braga',     'GEOJSON', 'Estacionamento de Braga',                     'CC-BY', 'ESTACIONAMENTO'),
    ('guimaraes-guimabus',    'cm-guimaraes', 'GTFS',    'Rede de Transporte Público Guimabus',         'CC-BY', 'TRANSPORTE'),
    ('guimaraes-contadores',  'cm-guimaraes', 'CSV',     'Contadores de Mobilidade de Guimarães',       'CC-BY-NC-2.0', 'MONITORIZACAO'),
    ('barcelos-rede-tp',      'cm-barcelos',  'GTFS',    'Rede de Transporte Público de Barcelos',      'CC-BY', 'TRANSPORTE'),
    ('famalicao-ciclovias',   'cm-famalicao', 'GEOJSON', 'Ciclovias de Vila Nova de Famalicão',         NULL, 'MOBILIDADE_SUAVE'),
    ('cim-ave-rede-tp',       'cim-ave',      'GTFS',    'Rede de Transporte Público CIM do Ave',       'CC-BY', 'TRANSPORTE'),
    ('cim-cavado-lote1',      'cim-cavado',   'GTFS',    'Rede CIM do Cávado – Lote 1 (Mov Cávado)',   'CC-BY', 'TRANSPORTE'),
    ('cim-cavado-lote2',      'cim-cavado',   'GTFS',    'Rede CIM do Cávado – Lote 2 (Transdev & Avic)', 'CC-BY', 'TRANSPORTE');

-- {UC8.1.d} Relatórios gerados por operador e período (UC8.1, passo 4), com o conteúdo tal como foi mostrado
CREATE TABLE relatorios (
    id             BIGSERIAL PRIMARY KEY,
    fonte          TEXT NOT NULL REFERENCES fontes(id),
    dias           INT NOT NULL,                  -- tamanho do período (0: todo o histórico)
    versao_regras  TEXT NOT NULL,
    conteudo       TEXT NOT NULL,                 -- o relatório em JSON
    gerado_em      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- exportações de cada relatório (UC8.2, passo 4; RFT03)
CREATE TABLE exportacoes_relatorio (
    id            BIGSERIAL PRIMARY KEY,
    relatorio_id  BIGINT NOT NULL REFERENCES relatorios(id),
    formato       TEXT NOT NULL,                  -- PDF
    em            TIMESTAMPTZ NOT NULL DEFAULT now()
);
