# MAP-Q — Momento 3

Implementação do percurso dos dados do cenário C1 do MAP-Q (submeter um dataset e publicá-lo), com
Apache Camel e Apache Kafka, seguindo a arquitetura do relatório do M2.

Um operador envia um ficheiro; o MAP-Q confirma a receção em menos de 2 segundos, valida-o nas cinco
dimensões de qualidade, dá-lhe pontuação e selo e publica-o no Portal MAP (simulado). As falhas geram
alertas para o publicador.

## Como correr

Requisitos: Docker com Docker Compose.

```bash
docker compose up --build          # arranca Kafka, PostgreSQL e os nós do MAP-Q
./demo.sh                          # noutra janela: percorre os cenários do M2
```

Para ver a elasticidade (DC9), com três réplicas do nó de validação:

```bash
docker compose up -d --scale validacao=3
./carga.sh 200 20                  # 200 envios, 20 de cada vez; mostra os tempos de resposta
```

Sem Docker, com Kafka e PostgreSQL já a correr: `mvn package` e depois `java -jar target/mapq.jar`
(corre todos os nós num só processo; ver as variáveis em `Config.java`).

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
| Nós da vista física                             | Um só programa; `MAPQ_NO` escolhe o nó (`docker-compose.yml`)  |
| Tópicos (Tabela 28) = pipes                     | `comum/Topicos.java`; criados pelo serviço `kafka-topicos`     |
| Mensagens dos diagramas (Tabela 34)             | `comum/Mensagens.java` (esquema com versão)                    |
| F1 Receber ficheiro (P1)                        | `rececao/RotasRececao.java`, `IdentificadorFormato.java`       |
| {UC1.4.c} Gestor do estado do envio             | `rececao/GestorEstadoEnvio.java`, `comum/EstadoEnvio.java`     |
| F3 Validar: router por formato (DC3)            | `avaliacao/RotasValidacao.java`                                |
| UC2.1 a UC2.5 (filters da rota GTFS)            | `avaliacao/gtfs/Verificacao*.java`                             |
| F4 Classificar: pontuação e selo (RN05, RN06)   | `avaliacao/RotasClassificacao.java`, `ClassificadorQualidade.java` |
| F5 Publicar + Ligação ao Portal MAP (DC7)       | `publicacao/RotasPublicacao.java`                              |
| F6 Gerar alerta, F7 Notificar (DC6)             | `alertas/RotasAlertas.java`                                    |
| Objetos de dados do 4SRS                        | `db/schema.sql` (cada tabela indica o objeto que realiza)      |
| Armazenamento dos ficheiros (DC4)               | `comum/ArmazenamentoObjetos.java`                              |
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

- Um broker Kafka em vez de três (o código não muda; muda só a configuração do cluster).
- Os ficheiros ficam num volume partilhado em vez de um armazenamento S3 (MinIO): trocar é
  reimplementar os dois métodos de `ArmazenamentoObjetos`.
- O Portal MAP é um simulador da API do CKAN (`ckan/RotasCkanSimulado.java`) e o email é simulado
  (fica no registo e na tabela `avisos`).
- Só o cenário C1. O tempo real (C2) e as tarefas periódicas ficam de fora; os tópicos `tempo-real` e
  `rejeitados` já são criados.
- Os tópicos do M2 com acentos (por exemplo `atualizações-de-selo`) não são nomes válidos no Kafka:
  usar nomes sem acentos.

## Testes

`mvn test` corre os testes do núcleo (validação, classificação, identificação do formato e transições de
estado), que não precisam de Kafka nem de base de dados.
