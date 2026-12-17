# MAP-Q — Momento 3

Implementação do percurso dos dados do cenário C1 do MAP-Q (submeter um dataset e publicá-lo), com
Apache Camel e Apache Kafka, seguindo a arquitetura do relatório do M2.

Um operador envia um ficheiro; o MAP-Q confirma a receção em menos de 2 segundos, valida-o nas cinco
dimensões de qualidade, dá-lhe pontuação e selo segundo as regras de negócio do M1 (RN01 a RN07, RN10, RN11) e
publica-o no Portal MAP (simulado). As falhas geram alertas para o publicador.

As alterações feitas na revisão de dezembro estão explicadas em [`docs/ALTERACOES_M3.md`](docs/ALTERACOES_M3.md).

## Como correr

Requisitos: Docker com Docker Compose (testado com o Docker Desktop no Windows, com os scripts no Git Bash). Não é
preciso instalar Java nem Maven: a imagem é compilada dentro do Docker.

Versões usadas: Java 21 (Eclipse Temurin), Apache Camel 4.8.0 (Java DSL), Apache Kafka 3.8.0 (imagem
`apache/kafka:3.8.0`, modo KRaft, 3 brokers), PostgreSQL 16, MinIO e HAProxy 2.9.

```bash
docker compose up --build          # arranca todos os nós da vista física do M2
```

Depois de mudar o esquema da base de dados (`db/schema.sql`) ou de atualizar o código para uma versão nova,
apague primeiro os dados antigos: `docker compose down -v`.

Depois abrir http://localhost:8081 (interface do MAP-Q, pelo balanceador de carga).

Para a demonstração pela linha de comandos: `./demo.sh` noutra janela.

Para ver a elasticidade (DC9), com mais réplicas do nó de validação:

```bash
docker compose up -d --scale validacao=4     # até 10 (os tópicos têm 12 partições)
./carga.sh 200 20                  # 200 envios por 10 datasets, 20 de cada vez: tempos de resposta e de processamento
```

Para a resiliência e as medições do relatório (secção 8):

```bash
./resiliencia.sh 100 10            # para uma réplica de validação e um broker durante a carga; nenhum envio se perde
./prazo.sh                         # portal em baixo mais do que o prazo: a publicação é cancelada e o publicador avisado
./medicoes.sh                      # depois do demo.sh: tempo de validação por ficheiro (RNF07) e até ao aviso (RNF08)
```

Se o computador tiver pouca memória, pode correr com uma réplica de cada nó:

```bash
docker compose up --build --scale web=1 --scale rececao=1 --scale validacao=1 --scale publicacao=1 --scale alertas=1
```

Para seguir um envio em todos os nós pelos registos (logs), com o identificador que o `demo.sh` mostra:

```bash
./seguir.sh <id-do-envio>          # linhas de todos os serviços com esse id, por ordem de tempo
```

### Configuração fora do código

Os nomes dos tópicos, os períodos e os limites leem-se de variáveis de ambiente (bloco `x-mapq` do
`docker-compose.yml`). Sem a variável, fica o valor do M2.

| Variável | Omissão | Para que serve |
|---|---|---|
| `TOPICO_F1_SAIDA` | `envios` | tópico onde a F1 entrega o envio |
| `TOPICO_F3_ENTRADA` / `TOPICO_F3_SAIDA` | `envios` / `validados` | tópicos da F3 |
| `TOPICO_F4_ENTRADA` / `TOPICO_F4_SAIDA` / `TOPICO_F4_FALHAS` | `validados` / `prontos-a-publicar` / `falhas` | tópicos da F4 |
| `TOPICO_F5_ENTRADA` / `TOPICO_F5_FALHAS` | `prontos-a-publicar` / `falhas` | tópicos da F5 (o segundo para a publicação cancelada) |
| `TOPICO_F6_ENTRADA` / `TOPICO_F6_SAIDA` / `TOPICO_F7_ENTRADA` | `falhas` / `avisos` / `avisos` | tópicos da F6 e da F7 |
| `TOPICO_REJEITADOS` | `rejeitados` | mensagens que um filter não consegue ler |
| `KAFKA_MAX_POLL_RECORDS` | `5` | mensagens lidas de cada vez por consumidor |
| `ESPERA_FALHA_MS` | `2000` | espera antes de repetir depois de uma falha passageira |
| `PUBLICACAO_ESPERA_INICIAL_MS` / `PUBLICACAO_ESPERA_MAXIMA_MS` | `2000` / `30000` | esperas da F5 quando o Portal MAP não responde |
| `PUBLICACAO_PRAZO_MS` | `3600000` (1 hora) | prazo para publicar, desde a classificação; depois a publicação é cancelada |

O prazo pode mudar-se sem editar ficheiros: `PUBLICACAO_PRAZO_MS=60000 docker compose up -d publicacao`.

### Teste de recombinação

```bash
./recombinar.sh
```

Acrescenta um filter novo, a F8 Auditar, entre a F4 e a F5, sem mudar o código dos outros filters: a F4 passa a
escrever no tópico `auditoria` (só configuração, em `docker-compose.recombinar.yml`), a F8 lê esse tópico, regista o
envio e entrega-o em `prontos-a-publicar`. O script envia um ficheiro com a F8 e mostra o caminho dele nos logs
(F4 → F8 → F5), retira a F8 e envia outro (F4 → F5), e no fim mostra os ficheiros que o commit da F8 acrescentou
(nenhum ficheiro existente foi alterado). O resultado fica em `recombinar.txt`, pronto para o relatório.

Sem Docker, com Kafka e PostgreSQL já a correr: `mvn package` e depois `java -jar target/mapq.jar`
(corre todos os nós num só processo e guarda os ficheiros numa pasta; ver as variáveis em `Config.java`).

## Nós da vista física (diagrama de instalação do M2)

| Nó do M2                         | Serviço no `docker-compose.yml`  | Artefacto            | Réplicas |
|----------------------------------|----------------------------------|----------------------|----------|
| Balanceador de carga (HAProxy)   | `balanceador`                    | `haproxy/haproxy.cfg`| 1        |
| Servidor web                     | `web`                            | `web.jar`            | 2        |
| Nó de consulta e administração   | dentro de `web`                  | `web.jar`            | (as do web) |
| Nó de receção (JVM + Apache Camel) | `rececao`                      | `rececao.jar`        | 2        |
| Nó de validação (JVM + Apache Camel) | `validacao`                  | `validacao.jar`      | 2 (até 10)|
| Nó de publicação                 | `publicacao`                     | `publicacao.jar`     | 2        |
| Nó de alertas                    | `alertas`                        | `alertas.jar`        | 2        |
| Cluster Kafka                    | `kafka-1`, `kafka-2`, `kafka-3`  | tópicos (3 cópias)   | 3 brokers|
| Servidor de base de dados        | `postgres`                       | base de dados map-q  | 1        |
| Armazenamento de objetos (S3)    | `minio`                          | contentor `mapq-envios` | 1     |
| Portal MAP (CKAN), externo       | `ckan-simulado`                  | simulador            | 1        |
| Servidor de email, externo       | simulado no nó de alertas        | —                    | —        |

O balanceador envia `/api/envios` para as réplicas do nó de receção, recusa `/interno` (só os nós do MAP-Q
falam com o Gestor do estado do envio) e envia o resto para as réplicas do servidor web.

Tópicos criados no cluster Kafka: `envios`, `tempo-real`, `validados`, `prontos-a-publicar`,
`atualizacoes-de-selo`, `tarefas-agendadas`, `falhas`, `avisos`, `pedidos-de-email` e `rejeitados` (12 partições,
3 cópias; `rejeitados` guarda as mensagens 30 dias). O C1 usa `envios`, `validados`, `prontos-a-publicar`,
`falhas`, `avisos` e `rejeitados`; os outros ficam prontos para os outros cenários. Os filters só comunicam por
estes tópicos: nenhuma rota chama outra nem lê da base de dados o que outra escreveu (ver
`docs/ALTERACOES_M3.md`, secção 6).

## O que a demonstração mostra

| Passo do `demo.sh`                     | Ficheiro de exemplo        | Resultado esperado                                         | No M1/M2             |
|----------------------------------------|----------------------------|------------------------------------------------------------|----------------------|
| GTFS válido                            | `gtfs/bom-tudo-certo.zip`  | 202 Aceite logo; selo Bom (100), indicado para o NAP       | S1, S2, DC2, RN02, RN06 |
| Falta o `stops.txt`                    | `gtfs/rejeitado-sem-paragens.zip` | Rejeitado; alerta e aviso ao publicador                    | RN05, DC6            |
| O mesmo problema outra vez             | `gtfs/rejeitado-sem-paragens.zip` | Rejeitado; junta-se ao alerta aberto, sem novo email       | UC5.1 2a             |
| Falhas Importantes                     | `gtfs/fraco-falhas-importantes.zip` | Publicado com selo Fraco, sem NAP; publicador avisado | RN04, RN06       |
| Só Avisos                              | `gtfs/aceitavel-so-avisos.zip` | Selo Aceitável, indicado para o NAP                    | RN03, RN06           |
| Calendário expirado                    | `gtfs/desatualizado-calendario-expirado.zip` | Publicado com selo Desatualizado, sem NAP, com aviso       | RN01, RN06           |
| Dataset sem licença (Ciclovias de Famalicão, como no portal) | `geojson/ciclovias-famalicao.geojson` | Falha Importante F06; selo Fraco | RN07                 |
| Portal MAP em baixo                    | `gtfs/bom-tudo-certo.zip`  | "a aguardar publicação"; publicado quando o portal volta   | S3, DC7, RNF05, RNF19 |
| Só os metadados falham                 | `gtfs/bom-tudo-certo.zip`  | "a aguardar metadados"; publicado quando voltam            | UC2.6.2 3a           |
| Portal em baixo mais do que o prazo (`prazo.sh`) | `gtfs/bom-tudo-certo.zip` | "publicação cancelada"; mensagem nos `rejeitados`, alerta e aviso ao publicador; o envio seguinte publicado resolve o alerta | DC7, RNF05 |
| Mensagem estragada no tópico `envios`  | —                          | Vai para `rejeitados`; o envio seguinte passa normalmente  | RNF19, DC6           |
| Fonte não registada, formato estranho  | —                          | 401 e 415, e a tentativa fica registada                    | UC1.2 2a, UC1.3 2a, RFT03 |
| CSV de uma fonte sem dataset CSV (CIM do Cávado) | `csv/bom-tudo-certo.csv` | 422 à entrada; o selo do `cim-cavado-lote1` não muda | RFT03                |
| Fonte com dois datasets GTFS, sem dizer qual (CIM do Cávado) | `gtfs/bom-tudo-certo.zip` | 422: a receção pede o `X-Dataset` | UC1.1 3a |
| Dados reais: Rede Guimabus             | `reais/guimaraes-guimabus.zip` | Selo Bom, 100 (até 24/12/2026; depois aviso A02 e, após 31/12, Desatualizado) | calibração |
| Dados reais: Contadores de Guimarães   | `reais/guimaraes-contadores.csv` | Selo Fraco, 68: coluna repetida (S08) e 13 colunas sem dados (S11) | calibração |
| Dados reais: Ciclovias de Famalicão    | `reais/famalicao-ciclovias.geojson` | Selo Fraco, 68: sem licença no portal (F06) | RN07, calibração |
| Dados reais: Rede da CIM do Ave        | `reais/cim-ave-rede-tp.zip` | Selo Fraco, 68: 9 troços a velocidade impossível (V07); 4674 paragens sem viagens (K09) | calibração |
| Dados reais: Rede TUBA de Barcelos     | `reais/barcelos-rede-tp.zip` | Selo Aceitável, 89: paragens sem viagens (K09) | calibração |
| Dados reais: Rede TUB de Braga         | `reais/braga-tub.zip` | Selo Desatualizado, 35: o calendário acabou a 12/10/2026 (A01); também V07, K09 e F03 | RN01, calibração |
| Dados reais: suportes de bicicletas de Braga | `reais/braga-estacionamento-bicicletas.geojson` | Selo Aceitável, 89: elementos sem identificador nem nome (G05) e identificadores repetidos (G08) | calibração |
| Dados reais: CIM do Cávado, lotes 1 e 2 | `reais/cim-cavado-lote1.zip`, `reais/cim-cavado-lote2.zip` | Selo Aceitável, 89: paragens sem viagens (K09) | calibração |
| GeoJSON, CSV e KML                     | os 5 casos de `geojson/`, `csv/` e `kml/` | Rota própria de cada formato, com as cinco verificações; os mesmos selos que no GTFS | DC3, UC2.1 a UC2.5 |

Os ficheiros de exemplo estão em `exemplos/`, uma subpasta por formato, com os mesmos cinco casos (Bom, Aceitável,
Fraco, Desatualizado, Rejeitado); o `exemplos/README.md` diz que fonte escolher e que falhas tem cada ficheiro.

### Fontes e datasets da demonstração

As fontes são as seis organizações que publicam no Minho Access Point ([minhoaccesspoint.eu](https://minhoaccesspoint.eu/organization)),
com alguns dos datasets que lá têm. Os nomes são reais; os contactos, as chaves e o conteúdo dos ficheiros
de exemplo são inventados para a demonstração.

| Fonte (`X-Fonte`, chave `demo-<fonte>`) | Datasets |
|-----------------------------------------|----------|
| Câmara Municipal de Braga (`cm-braga`)  | Rede de Transporte Público (GTFS, horários dos TUB) · Pontos de Carregamento Elétrico (KML) · Parques de Estacionamento (GeoJSON) |
| Câmara Municipal de Guimarães (`cm-guimaraes`) | Rede de Transporte Público Guimabus (GTFS, CC BY) · Contadores de Mobilidade (CSV, CC BY-NC 2.0) |
| Câmara Municipal de Barcelos (`cm-barcelos`) | Rede de Transporte Público (GTFS) |
| Câmara Municipal de V. N. de Famalicão (`cm-famalicao`) | Ciclovias (GeoJSON, sem licença no portal: caso real da RN07) |
| CIM do Ave (`cim-ave`)                  | Rede de Transporte Público (GTFS) |
| CIM do Cávado (`cim-cavado`)            | Rede de Transporte Público, Lote 1 (GTFS, Mov Cávado) · Lote 2 (GTFS, Transdev & Avic) |

**Escolher o dataset.** No ecrã, o publicador escolhe a fonte e, dentro dela, o dataset a atualizar; cada dataset
recebe ficheiros de um só formato. Pela API, o dataset vai no cabeçalho `X-Dataset` (por exemplo
`-H "X-Dataset: braga-carregamento"`); um ficheiro de outro formato, ou um dataset de outra fonte, é recusado com
422 e fica registado nas tentativas recusadas. Sem `X-Dataset`, vale o único dataset da fonte com o formato do
ficheiro; se a fonte tiver vários datasets desse formato, o envio é recusado e pede-se o `X-Dataset`.

O estado e o relatório de cada envio (falhas por ficheiro e linha, pontuação das seis dimensões, indicação NAP,
histórico de estados) ficam em `GET /api/envios/{id}`. O ficheiro original de um envio aprovado fica em
`GET /api/envios/{id}/ficheiro` (é a ligação que o Portal MAP recebe em cada versão publicada).

## Estrutura do projeto

```
Map-Q/
├── docker-compose.yml, Dockerfile   os nós do M2 em contentores (um jar por nó)
├── pom.xml                          compilação: Java 21, Apache Camel 4.8
├── demo.sh, carga.sh                demonstração dos cenários e teste de carga (Git Bash)
├── db/schema.sql                    base de dados (os objetos de dados do 4SRS) e dados iniciais
├── haproxy/                         balanceador à frente dos nós de receção
├── exemplos/                        ficheiros de exemplo, uma pasta por formato (ver exemplos/README.md)
├── docs/                            ALTERACOES_M3.md (o que mudou e porquê) e logotipo/
└── src/
    ├── main/java/pt/uminho/mapq/
    │   ├── comum/                   partilhado por todos os nós: mensagens, tópicos, estados, base de dados, armazenamento
    │   ├── rececao/                 nó de receção: F1 Receber ficheiro, identificação do formato
    │   ├── avaliacao/               nó de validação: F3 Validar e F4 Classificar
    │   │   ├── gtfs/                rota GTFS: uma classe por verificação (UC2.1 a UC2.5)
    │   │   ├── geojson/, csv/, kml/ rotas dos outros formatos (DC3): um validador por formato
    │   ├── publicacao/              nó de publicação: F5 Publicar, ligação ao Portal MAP
    │   ├── alertas/                 nó de alertas: F6 Gerar alerta e F7 Notificar
    │   ├── web/                     servidor da interface e da API de consulta
    │   ├── ckan/                    simulador do Portal MAP (CKAN), só para a demonstração
    │   └── Aplicacao.java           todos os nós num só processo (para correr sem Docker)
    ├── main/resources/web/          a página (index.html) e as imagens
    └── test/java/                   testes do núcleo (mvn test)
```

Em cada nó, `No*.java` arranca o nó e `Rotas*.java` tem as rotas do Camel (os filters e os pipes).

## Da arquitetura do M2 ao código

| M2                                              | Código                                                        |
|-------------------------------------------------|---------------------------------------------------------------|
| Nós da vista física                             | Um jar por nó (`*/No*.java`), arrancados pelo `docker-compose.yml` |
| Tópicos (Tabela 28) = pipes                     | `comum/Topicos.java`; criados pelo serviço `kafka-topicos`     |
| Mensagens dos diagramas (Tabela 34)             | `comum/Mensagens.java` (esquema com versão)                    |
| Falhas passageiras e permanentes (RNF05, RNF19) | `comum/ErrosPassageiros.java`; `doTry`/`doCatch` em cada rota  |
| F1 Receber ficheiro (P1)                        | `rececao/RotasRececao.java`, `IdentificadorFormato.java`       |
| {UC1.4.c} Gestor do estado do envio             | `rececao/GestorEstadoEnvio.java`, `comum/EstadoEnvio.java`     |
| F3 Validar: router por formato (DC3)            | `avaliacao/RotasValidacao.java`                                |
| UC2.1 a UC2.5 (filters da rota GTFS)            | `avaliacao/gtfs/Verificacao*.java`                             |
| UC2.1 a UC2.5 nas rotas GeoJSON, CSV e KML      | `avaliacao/geojson`, `csv` e `kml` (um validador por formato); regras partilhadas em `avaliacao/VerificacoesComuns.java` |
| F4 Classificar: selo (RN01 a RN05), pontuação (RN11), NAP (RN06) | `avaliacao/RotasClassificacao.java`, `ClassificadorQualidade.java` |
| F5 Publicar + Ligação ao Portal MAP (UC2.6.2, DC7) | `publicacao/RotasPublicacao.java` (versão e metadados em dois passos) |
| F6 Gerar alerta, F7 Notificar (UC5.1, UC5.2, DC6) | `alertas/RotasAlertas.java` (F6 → F7 dentro do nó, sem tópico) |
| Servidor web (interface)                        | `web/RotasWeb.java`, `resources/web/index.html`                |
| Objetos de dados do 4SRS                        | `db/schema.sql` (cada tabela indica o objeto que realiza)      |
| Armazenamento de objetos (DC4)                  | `comum/ArmazenamentoS3.java` (API S3, MinIO)                   |
| Resultados imutáveis (DC8)                      | só INSERT no código e gatilhos na base de dados que impedem UPDATE/DELETE |

## Regras de validação GTFS

Gravidades como no M1 (Tabela 26): **Bloqueante** (B), **Importante** (I) e **Aviso** (A).

| Dimensão     | Regras                                                                                           |
|--------------|--------------------------------------------------------------------------------------------------|
| Completude   | C01 ZIP ilegível (B) · C02 ficheiro obrigatório em falta (B) · C03 sem calendário (B) · C04 coluna obrigatória em falta (B) · C05 valor obrigatório vazio (I) · C06 ficheiro sem dados (B) |
| Valores      | V01 coordenadas inválidas (I) · V02 paragem longe do território do Pentágono Urbano, a mais de cerca de 50 km (I) · V03 route_type inválido (I) · V04 hora inválida (I) · V05 data inválida (I) · V06 stop_sequence não inteiro (I) · V07 velocidade impossível entre paragens seguidas, mais de 150 km/h (I) |
| Atualidade   | A01 calendário expirado (I; RN01, selo Desatualizado) · A02 expira em 7 dias (A; RN10, aviso preventivo ao publicador) · A03 validade indeterminada (I) |
| Consistência | K01 linha inexistente · K02 serviço sem calendário · K03 viagem inexistente · K04 paragem inexistente · K07 partida antes da chegada (I) · K05 viagem sem horários · K06 identificador repetido · K08 horário repetido (A) · K09 paragens sem viagens (A) |
| Conformidade | F01 fuso horário inválido · F02 URL inválido · F04 falta agency_id com vários operadores · F05 linha sem nome · F06 dataset sem licença, RN07 (I) · F03 sem feed_info.txt (A) |
| Processamento | P01 não foi possível validar o ficheiro · P02 ficheiro demasiado grande para validar (B) |

## Regras de validação dos outros formatos

As mesmas cinco dimensões (UC2.1 a UC2.5), com as regras do standard de cada formato. A atualidade usa a data de
fim de validade, quando o ficheiro a tem (`valido_ate` no GeoJSON e no CSV; `TimeSpan/end` ou um dado
`valido_ate` no KML), com as mesmas regras do GTFS: A01 expirado (I; RN01, Desatualizado) e A02 a expirar (A; RN10).
Sem essa data não há falha, porque estes formatos não a exigem.

| Dimensão     | GeoJSON (RFC 7946)                                   | CSV (RFC 4180)                                       | KML (OGC KML 2.2)                                   |
|--------------|------------------------------------------------------|------------------------------------------------------|-----------------------------------------------------|
| Completude   | G01 não é JSON (B) · G03 sem elementos (B) · G04 elemento sem geometria (I) · G05 sem identificador nem nome (A) | S01 sem dados (B) · S03 valor em falta (I) · S11 coluna sem dados em nenhuma linha (A) | M01 não é XML (B) · M02 sem Placemark (B) · M03 sem geometria (I) · M04 sem nome (A) |
| Valores      | G06 coordenadas inválidas (I) · G07 longe do território (I) | S04 hora inválida (I) · S05 coordenadas inválidas (I) · S06 texto numa coluna numérica (I) · S10 longe do território (I) | M05 coordenadas inválidas (I) · M06 longe do território (I) |
| Atualidade   | A01, A02                                             | A01, A02                                             | A01, A02                                            |
| Consistência | G08 identificador repetido (A) · G09 elemento repetido (A) | S02 número de colunas diferente do cabeçalho (I) · S07 linha repetida (A) | M07 identificador repetido (A) · M10 elemento repetido (A) |
| Conformidade | G02 não é FeatureCollection (B) · G10 geometria desconhecida (I) · G11 elemento que não é Feature (I) · G12 membro `crs` (A) | S08 coluna sem nome ou repetida (I) · S09 não está em UTF-8 (I) | M08 a raiz não é `<kml>` (B) · M09 sem o espaço de nomes do KML 2.2 (I) |

A licença (F06, RN07), o processamento (P01, P02) e a classificação (F4) são iguais para todos os formatos.

**Ligar e desligar regras (UC11.4).** A lista de todas as regras, com o código, a dimensão, a gravidade e os
formatos, está em `avaliacao/CatalogoRegras.java`. No ecrã de regras (passo 1), o Gestor do Pentágono desliga ou
volta a ligar cada uma; a escolha fica na versão das regras (coluna `regras_desligadas`) e só vale para os envios
seguintes. A validação (F3) deixa de registar as falhas das regras desligadas. As obrigatórias têm cadeado e não se
podem desligar (fluxo 2a; o servidor recusa com 422): as Bloqueantes, exigidas pelo standard do formato, e as que
vêm de regras de negócio do M1 (A01 da RN01, A02 da RN10, F06 da RN07).

**Selo** (M1, secção 7.5, por esta ordem): RN05 com uma falha Bloqueante o envio é rejeitado; RN01 calendário
expirado dá Desatualizado; RN04 com uma falha Importante dá Fraco; RN03 só com Avisos dá Aceitável; RN02 sem
falhas dá Bom. **Publicação** (RN06): todos os selos são publicados, mas só Bom e Aceitável são indicados para o
NAP; Fraco e Desatualizado avisam o publicador.

**Pontuação** (RN11, revista no M3), em três passos:
1. *Nota de cada dimensão.* As cinco dimensões do ficheiro começam em 100 e perdem 25 pontos por cada regra
   diferente com falhas Importantes e 5 por cada regra com Avisos (com o calendário expirado, a atualidade fica a
   0). A sexta, a regularidade de envio, vem do histórico do dataset (UC2.6.1, passo 3): a percentagem dos últimos
   6 intervalos entre envios que chegaram dentro dos 30 dias da RN08 (primeiro envio: 100).
2. *Média ponderada* das seis notas, com pesos iguais por omissão.
3. *Posição na faixa do selo.* O selo continua a ser decidido pelas falhas (acima); a média coloca o dataset
   dentro da faixa de pontos do seu selo: Bom 90–100, Aceitável 70–89, Fraco 40–69, Desatualizado 20–39
   (pontuação = mínimo + média ÷ 100 × largura). Ex.: só falta a licença → selo Fraco, média 96 → 68 pontos.
   Assim, um selo melhor tem sempre mais pontos do que um pior.

Todos estes valores (pesos, pontos por falha, faixas, prazos das RN08 e RN10, regras desligadas) estão na tabela `regras_qualidade`,
com versões, e mudam-se no ecrã **Regras de qualidade** (`http://localhost:8081/regras`, botão no cabeçalho do
painel; UC11.2 a UC11.4). O ecrã explica o cálculo, mostra o efeito num exemplo e nos datasets atuais, recusa
valores incoerentes (UC11.3, fluxo 3a) e só guarda com a chave do Gestor do Pentágono (na demonstração,
`demo-gestor`). Cada alteração cria uma versão nova, registada com o nome do gestor e o motivo, que só vale para
os envios seguintes (RFT03, RFT04). A configuração é feita pelo Gestor do Pentágono no ecrã (UC11.3); o ecrã
comunica com o servidor web por pedidos internos (`/api/regras` e `/api/regras/simular`), como o resto do painel.

**Evolução de um dataset (UC4.3, UC6.2, UC7.2).** Clicar num dataset nos **Selos atuais** (ou em "Ver a evolução
do dataset", no relatório de um envio) abre a evolução desse dataset: a pontuação de cada envio sobre as faixas dos
selos, com os rejeitados e as mudanças de versão das regras marcados; a nota de cada dimensão ao longo do tempo; e
a lista dos envios, que abre o relatório de cada um. Os dados vêm de `GET /api/datasets/{dataset}/historico`.

**Comparar autoridades (UC4.2, UC9.1, UC9.2).** O ecrã **Autoridades** (`http://localhost:8081/autoridades`, no
cabeçalho) junta as pontuações dos datasets por autoridade e por vertical do MAP (M1, Tabela 5): a classificação das
autoridades pela pontuação média dos seus datasets, com a % de envios sem falhas, os rejeitados, o tempo médio de
correção e a evolução face ao período anterior; e uma tabela das autoridades em cada vertical, com "sem dados
publicados" onde não há datasets. Os dados vêm de `GET /api/autoridades?dias=30` (`dias=0`: todo o histórico).

**Avaliar um ficheiro sem o sistema a correr (`ferramentas/Avaliar.java`).** Faz a validação (F3) e a
classificação (F4) de um ficheiro, com as regras por omissão, e mostra o selo, a pontuação, a nota de cada dimensão
e as falhas. Serve para experimentar ficheiros reais do portal MAP (ver `docs/ALTERACOES_M3.md`, secção 5).
Precisa de Java 21 e Maven:

```
mvn -q package
java -cp "target/classes;target/lib/*" ferramentas/Avaliar.java GTFS ficheiro.zip
java -cp "target/classes;target/lib/*" ferramentas/Avaliar.java CSV ficheiro.csv semLicenca 2026-12-11
```

(no Git Bash/Windows o separador é `;`; em Linux/macOS é `:`). `semLicenca` junta a falha F06; a data é a do dia
da validação.

**Filtros e alertas no painel (UC7.1, UC7.3).** Por cima dos selos atuais, os filtros de autoridade, vertical e
selo aplicam-se aos selos, aos envios recentes e aos alertas. O cartão **Alertas** separa os alertas por resolver dos
resolvidos: um alerta fica resolvido quando chega um envio Bom ou Aceitável do mesmo dataset (ou, no aviso de
validade a expirar, um envio com a validade em dia). Os dados vêm de `GET /api/alertas`.

**Relatório por operador (UC8.1, UC8.2).** No ecrã Autoridades, o botão **Relatório** de cada autoridade abre o
relatório de qualidade desse operador no período escolhido: a pontuação e a sua evolução, os envios rejeitados, as
falhas de transmissão, as falhas mais frequentes, os alertas e os tempos de correção. **Guardar em PDF** abre a
impressão do browser (escolher "Guardar como PDF") e regista a exportação. Os dados vêm de
`GET /api/autoridades/{fonte}/relatorio?dias=30`; cada pedido fica guardado com um número.

## Simplificações em relação ao M2

- Tudo corre num só computador, com Docker. Por isso há uma réplica do balanceador, da base de dados
  (sem réplica de leitura) e do armazenamento de objetos, em vez das réplicas do diagrama de instalação.
- As ligações são HTTP e não HTTPS (não há certificados numa demonstração local).
- O Portal MAP é um simulador da API do CKAN (`ckan/RotasCkanSimulado.java`) e o email é simulado
  (fica no registo e na tabela `avisos`, e aparece na interface).
- O nó de consulta e administração não é um nó à parte: os seus componentes (o gerador de relatórios, UC8, e o
  gestor de regras de qualidade, UC11) correm no servidor web, porque têm pouca carga e nenhum prazo apertado.
  O gestor de contas (UC12) não foi implementado: as fontes e os gestores entram com chaves fixas (`demo-<id>`).
- Só o cenário C1. O nó de tarefas periódicas é de outros cenários e fica de fora; os tópicos que usa já são
  criados. Por isso o escalamento de alertas (UC5.3) e o alerta de
  dataset sem envios há 30 dias (RN08) não estão implementados; a RN08 entra só na regularidade da pontuação.
- O tipo de dataset (UC1.3, passo 3) não muda as regras: há um só conjunto de regras ativo para todos.
- Cada fonte tem os seus datasets, um por formato, registados com a fonte (tabela `catalogo`); um ficheiro
  num formato para o qual a fonte não tem dataset é recusado à entrada (422). No portal real, um dataset pode ter
  o mesmo conteúdo em vários formatos (por exemplo, os carregadores de Braga em GeoJSON, KML e CSV); aqui cada
  dataset tem um só formato, e só estão registados alguns dos datasets de cada organização.
- As rotas de GeoJSON, CSV e KML (DC3) fazem as cinco verificações, mas com menos regras do que o GTFS: estes
  formatos não têm um standard de transportes com ficheiros e referências obrigatórios.
- Os tópicos do M2 com acentos (por exemplo `atualizações-de-selo`) não são nomes válidos no Kafka:
  usam-se nomes sem acentos.

## Testes

`mvn test` corre os 57 testes automáticos: os do núcleo (validação, regras do selo, pontuação, identificação do
formato, leitura dos ficheiros GTFS, falhas passageiras e permanentes e transições de estado) e os das rotas de
cada filter, com mensagens válidas e inválidas. Nenhum precisa de Kafka nem de base de dados. Também correm dentro do `docker compose up --build`, ao compilar a imagem.

Os testes das rotas (`src/test/java/pt/uminho/mapq/rotas`) correm cada filter (F1, F3, F4, F5, F6, F7 e F8) com uma
mensagem válida e uma inválida. A rota corre num contexto Camel próprio, com os tópicos Kafka, o Portal MAP e a
base de dados simulados (`Bancada` e `Falsos`), e verifica-se o que o filter escreve em cada tópico de saída: uma
mensagem válida vai para o tópico seguinte, e uma mensagem que não se lê vai para `rejeitados`. Na F5 há também os
dois lados do prazo de publicação: com o portal em baixo e o prazo já passado, a publicação é cancelada (mensagem
em `rejeitados` e falha em `falhas`); dentro do prazo, a F5 volta a tentar e publica quando o portal responde.
