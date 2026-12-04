# MAP-Q — Momento 3

Implementação do percurso dos dados do cenário C1 do MAP-Q (submeter um dataset e publicá-lo), com
Apache Camel e Apache Kafka, seguindo a arquitetura do relatório do M2.

Um operador envia um ficheiro; o MAP-Q confirma a receção em menos de 2 segundos, valida-o nas cinco
dimensões de qualidade, dá-lhe pontuação e selo e publica-o no Portal MAP (simulado). As falhas geram
alertas para o publicador.

## Como correr

Requisitos: Docker com Docker Compose.

```bash
docker compose up --build          # arranca todos os nós da vista física do M2
```

Depois abrir http://localhost:8081 (interface do MAP-Q, pelo balanceador de carga). A consola do
armazenamento de objetos (MinIO) fica em http://localhost:9001 (utilizador `mapq`, palavra-passe `mapq-segredo`).

Para a demonstração pela linha de comandos: `./demo.sh` noutra janela.

Para ver a elasticidade (DC9), com mais réplicas do nó de validação:

```bash
docker compose up -d --scale validacao=4
./carga.sh 200 20                  # 200 envios, 20 de cada vez; mostra os tempos de resposta
```

Se o computador tiver pouca memória, pode correr com uma réplica de cada nó:

```bash
docker compose up --build --scale web=1 --scale rececao=1 --scale validacao=1 --scale publicacao=1 --scale alertas=1
```

Sem Docker, com Kafka e PostgreSQL já a correr: `mvn package` e depois `java -jar target/mapq.jar`
(corre todos os nós num só processo e guarda os ficheiros numa pasta; ver as variáveis em `Config.java`).

## Nós da vista física (diagrama de instalação do M2)

| Nó do M2                         | Serviço no `docker-compose.yml`  | Artefacto            | Réplicas |
|----------------------------------|----------------------------------|----------------------|----------|
| Balanceador de carga (HAProxy)   | `balanceador`                    | `haproxy/haproxy.cfg`| 1        |
| Servidor web                     | `web`                            | `web.jar`            | 2        |
| Nó de receção (JVM + Apache Camel) | `rececao`                      | `rececao.jar`        | 2        |
| Nó de validação (JVM + Apache Camel) | `validacao`                  | `validacao.jar`      | 2 (até 6)|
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
`atualizacoes-de-selo`, `tarefas-agendadas`, `falhas`, `pedidos-de-email` e `rejeitados` (6 partições,
3 cópias). Os do C1 são usados pelo código; os outros ficam prontos para os outros cenários.

## O que a demonstração mostra

| Passo do `demo.sh`                 | Ficheiro de exemplo        | Resultado esperado                                | No M2             |
|------------------------------------|----------------------------|---------------------------------------------------|-------------------|
| GTFS válido                        | `gtfs-valido.zip`          | 202 Aceite logo; selo Bom (100); publicado        | S1, S2, DC2       |
| Falta o `stops.txt`                | `gtfs-sem-paragens.zip`    | Rejeitado; alerta e aviso ao publicador           | RN05, DC6         |
| Calendário expirado                | `gtfs-expirado.zip`        | Selo Desatualizado; publicado com aviso           | RN01, RN06        |
| Portal MAP em baixo                | `gtfs-com-falhas.zip`      | "a aguardar publicação"; publicado quando o portal volta | S3, DC7, RNF05 |
| Fonte não registada                | —                          | 401                                               | RFT03             |
| GeoJSON                            | `paragens.geojson`         | Rota própria do formato                           | DC3               |

O estado e o relatório de cada envio (falhas por ficheiro e linha, pontuação por dimensão, histórico de
estados) ficam em `GET /api/envios/{id}`.

## Da arquitetura do M2 ao código

| M2                                              | Código                                                        |
|-------------------------------------------------|---------------------------------------------------------------|
| Nós da vista física                             | Um jar por nó (`*/No*.java`), arrancados pelo `docker-compose.yml` |
| Tópicos (Tabela 28) = pipes                     | `comum/Topicos.java`; criados pelo serviço `kafka-topicos`     |
| Mensagens dos diagramas (Tabela 34)             | `comum/Mensagens.java` (esquema com versão)                    |
| F1 Receber ficheiro (P1)                        | `rececao/RotasRececao.java`, `IdentificadorFormato.java`       |
| {UC1.4.c} Gestor do estado do envio             | `rececao/GestorEstadoEnvio.java`, `comum/EstadoEnvio.java`     |
| F3 Validar: router por formato (DC3)            | `avaliacao/RotasValidacao.java`                                |
| UC2.1 a UC2.5 (filters da rota GTFS)            | `avaliacao/gtfs/Verificacao*.java`                             |
| F4 Classificar: pontuação e selo (RN05, RN06)   | `avaliacao/RotasClassificacao.java`, `ClassificadorQualidade.java` |
| F5 Publicar + Ligação ao Portal MAP (DC7)       | `publicacao/RotasPublicacao.java`                              |
| F6 Gerar alerta, F7 Notificar (DC6)             | `alertas/RotasAlertas.java` (pelo tópico `pedidos-de-email`)   |
| Servidor web (interface)                        | `web/RotasWeb.java`, `resources/web/index.html`                |
| Objetos de dados do 4SRS                        | `db/schema.sql` (cada tabela indica o objeto que realiza)      |
| Armazenamento de objetos (DC4)                  | `comum/ArmazenamentoS3.java` (API S3, MinIO)                   |
| Resultados imutáveis (DC8)                      | só INSERT no código e gatilhos na base de dados que impedem UPDATE/DELETE |

## Regras de validação GTFS

| Dimensão     | Regras                                                                                           |
|--------------|--------------------------------------------------------------------------------------------------|
| Completude   | C01 ZIP ilegível · C02 ficheiro obrigatório em falta · C03 sem calendário · C04 coluna obrigatória em falta · C05 valor obrigatório vazio · C06 ficheiro sem dados |
| Valores      | V01 coordenadas inválidas · V02 paragem fora do Minho (aviso) · V03 route_type inválido · V04 hora inválida · V05 data inválida · V06 stop_sequence não inteiro |
| Atualidade   | A01 calendário expirado (RN01, selo Desatualizado) · A02 expira em 7 dias (RN10, aviso) · A03 validade indeterminada |
| Consistência | K01 linha inexistente · K02 serviço sem calendário · K03 viagem inexistente · K04 paragem inexistente · K05 viagem sem horários (aviso) · K06 identificador repetido · K07 partida antes da chegada |
| Conformidade | F01 fuso horário inválido · F02 URL inválido · F03 sem feed_info.txt (aviso) · F04 falta agency_id com vários operadores · F05 linha sem nome |

C01 a C04 e C06 são bloqueantes (RN05). A pontuação de cada dimensão começa em 100 e perde 25 pontos por
regra com erros e 5 por regra com avisos; a pontuação global é a média pesada (RN11, pesos iguais). Selo:
Bom a partir de 85, Aceitável a partir de 60, Fraco abaixo; Desatualizado se o calendário expirou. Estes
valores estão na tabela `regras_qualidade` e são propostas a confirmar com o cliente.

## Simplificações em relação ao M2

- Tudo corre num só computador, com Docker. Por isso há uma réplica do balanceador, da base de dados
  (sem réplica de leitura) e do armazenamento de objetos, em vez das réplicas do diagrama de instalação.
- As ligações são HTTP e não HTTPS (não há certificados numa demonstração local).
- O Portal MAP é um simulador da API do CKAN (`ckan/RotasCkanSimulado.java`) e o email é simulado
  (fica no registo e na tabela `avisos`, e aparece na interface).
- Só o cenário C1. O nó de consulta e administração e o nó de tarefas periódicas são de outros cenários e
  ficam de fora; os tópicos que usam já são criados.
- Os tópicos do M2 com acentos (por exemplo `atualizações-de-selo`) não são nomes válidos no Kafka:
  usam-se nomes sem acentos.

## Testes

`mvn test` corre os testes do núcleo (validação, classificação, identificação do formato e transições de
estado), que não precisam de Kafka nem de base de dados.
