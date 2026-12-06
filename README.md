# MAP-Q — Momento 3

Implementação do percurso dos dados do cenário C1 do MAP-Q (submeter um dataset e publicá-lo), com
Apache Camel e Apache Kafka, seguindo a arquitetura do relatório do M2.

Um operador envia um ficheiro; o MAP-Q confirma a receção em menos de 2 segundos, valida-o nas cinco
dimensões de qualidade, dá-lhe pontuação e selo segundo as regras de negócio do M1 (RN01 a RN07, RN10, RN11) e
publica-o no Portal MAP (simulado). As falhas geram alertas para o publicador.

As alterações feitas na revisão de dezembro estão explicadas em [`docs/ALTERACOES_M3.md`](docs/ALTERACOES_M3.md).

## Como correr

Requisitos: Docker com Docker Compose.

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
`atualizacoes-de-selo`, `tarefas-agendadas`, `falhas`, `pedidos-de-email` e `rejeitados` (12 partições,
3 cópias; `rejeitados` guarda as mensagens 30 dias). O C1 usa `envios`, `validados`, `prontos-a-publicar`,
`falhas` e `rejeitados`; os outros ficam prontos para os outros cenários. Entre F6 e F7 não há tópico: como no
M2, a mensagem avisar(alerta) é assíncrona dentro do nó de alertas (fila `seda` do Camel).

## O que a demonstração mostra

| Passo do `demo.sh`                     | Ficheiro de exemplo        | Resultado esperado                                         | No M1/M2             |
|----------------------------------------|----------------------------|------------------------------------------------------------|----------------------|
| GTFS válido                            | `gtfs-valido.zip`          | 202 Aceite logo; selo Bom (100), indicado para o NAP       | S1, S2, DC2, RN02, RN06 |
| Falta o `stops.txt`                    | `gtfs-sem-paragens.zip`    | Rejeitado; alerta e aviso ao publicador                    | RN05, DC6            |
| O mesmo problema outra vez             | `gtfs-sem-paragens.zip`    | Rejeitado; junta-se ao alerta aberto, sem novo email       | UC5.1 2a             |
| Falhas Importantes                     | `gtfs-com-falhas.zip`      | Publicado com selo Fraco, sem NAP; publicador avisado      | RN04, RN06           |
| Calendário expirado                    | `gtfs-expirado.zip`        | Publicado com selo Desatualizado, sem NAP, com aviso       | RN01, RN06           |
| Dataset sem licença (fonte `cmg`)      | `gtfs-valido.zip`          | Falha Importante F06; selo Fraco                           | RN07                 |
| Portal MAP em baixo                    | `gtfs-valido.zip`          | "a aguardar publicação"; publicado quando o portal volta   | S3, DC7, RNF05, RNF19 |
| Só os metadados falham                 | `gtfs-valido.zip`          | "a aguardar metadados"; publicado quando voltam            | UC2.6.2 3a           |
| Mensagem estragada no tópico `envios`  | —                          | Vai para `rejeitados`; o envio seguinte passa normalmente  | RNF19, DC6           |
| Fonte não registada, formato estranho  | —                          | 401 e 415, e a tentativa fica registada                    | UC1.2 2a, UC1.3 2a, RFT03 |
| GeoJSON e CSV                          | `paragens.geojson`, `ocupacao.csv` | Rota própria do formato                            | DC3                  |

O estado e o relatório de cada envio (falhas por ficheiro e linha, pontuação das seis dimensões, indicação NAP,
histórico de estados) ficam em `GET /api/envios/{id}`. O ficheiro original de um envio aprovado fica em
`GET /api/envios/{id}/ficheiro` (é a ligação que o Portal MAP recebe em cada versão publicada).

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
| Valores      | V01 coordenadas inválidas (I) · V02 paragem fora do território do Pentágono Urbano (I) · V03 route_type inválido (I) · V04 hora inválida (I) · V05 data inválida (I) · V06 stop_sequence não inteiro (I) |
| Atualidade   | A01 calendário expirado (I; RN01, selo Desatualizado) · A02 expira em 7 dias (A; RN10, aviso preventivo ao publicador) · A03 validade indeterminada (I) |
| Consistência | K01 linha inexistente · K02 serviço sem calendário · K03 viagem inexistente · K04 paragem inexistente · K07 partida antes da chegada (I) · K05 viagem sem horários · K06 identificador repetido · K08 horário repetido (A) |
| Conformidade | F01 fuso horário inválido · F02 URL inválido · F04 falta agency_id com vários operadores · F05 linha sem nome · F06 dataset sem licença, RN07 (I) · F03 sem feed_info.txt (A) |
| Processamento | P01 não foi possível validar o ficheiro · P02 ficheiro demasiado grande para validar (B) |

**Selo** (M1, secção 7.5, por esta ordem): RN05 com uma falha Bloqueante o envio é rejeitado; RN01 calendário
expirado dá Desatualizado; RN04 com uma falha Importante dá Fraco; RN03 só com Avisos dá Aceitável; RN02 sem
falhas dá Bom. **Publicação** (RN06): todos os selos são publicados, mas só Bom e Aceitável são indicados para o
NAP; Fraco e Desatualizado avisam o publicador.

**Pontuação** (RN11): média ponderada de seis dimensões, com pesos iguais. As cinco primeiras começam em 100 e
perdem 25 pontos por regra com falhas Importantes e 5 por regra com Avisos (com o calendário expirado, a
atualidade fica a 0). A sexta, a regularidade de envio, vem do histórico do dataset: 100 se o envio anterior foi
há 30 dias ou menos (RN08), e menos 25 por cada 30 dias de atraso. A pontuação não decide o selo. Os valores
estão na tabela `regras_qualidade` e são propostas a confirmar com o cliente.

## Simplificações em relação ao M2

- Tudo corre num só computador, com Docker. Por isso há uma réplica do balanceador, da base de dados
  (sem réplica de leitura) e do armazenamento de objetos, em vez das réplicas do diagrama de instalação.
- As ligações são HTTP e não HTTPS (não há certificados numa demonstração local).
- O Portal MAP é um simulador da API do CKAN (`ckan/RotasCkanSimulado.java`) e o email é simulado
  (fica no registo e na tabela `avisos`, e aparece na interface).
- Só o cenário C1. O nó de consulta e administração e o nó de tarefas periódicas são de outros cenários e
  ficam de fora; os tópicos que usam já são criados. Por isso o escalamento de alertas (UC5.3) e o alerta de
  dataset sem envios há 30 dias (RN08) não estão implementados; a RN08 entra só na regularidade da pontuação.
- O tipo de dataset (UC1.3, passo 3) não muda as regras: há um só conjunto de regras ativo para todos.
- Os tópicos do M2 com acentos (por exemplo `atualizações-de-selo`) não são nomes válidos no Kafka:
  usam-se nomes sem acentos.

## Testes

`mvn test` corre os testes do núcleo (validação, regras do selo, pontuação, identificação do formato, leitura
dos ficheiros GTFS, falhas passageiras e permanentes e transições de estado), que não precisam de Kafka nem de
base de dados. Também correm dentro do `docker compose up --build`, ao compilar a imagem.
