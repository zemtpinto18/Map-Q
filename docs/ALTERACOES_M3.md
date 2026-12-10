# Alterações ao código do C1 (revisão de 6 de dezembro de 2026)

Revisão do código do cenário C1 contra o que ficou decidido no M1 (casos de uso e regras de negócio) e no M2
(arquitetura, decisões de conceção, Pipes and Filters, Reactive Manifesto). Cada alteração diz **o que mudou**,
**porquê** e **onde**.

Para correr a versão nova é preciso apagar os dados antigos uma vez, porque o esquema da base de dados mudou:

```bash
docker compose down -v
docker compose up --build
```

---

## 1. Regras de negócio: o selo passa a seguir o M1

**1.1 O selo segue as RN01 a RN05, e não limiares de pontuação.**
- *Antes*: o selo vinha da pontuação (Bom a partir de 85, Aceitável a partir de 60, Fraco abaixo).
- *Agora*: segue a ordem da secção 7.5 do M1: Bloqueante → rejeitado (RN05); calendário expirado → Desatualizado
  (RN01); alguma falha Importante → Fraco (RN04); só Avisos → Aceitável (RN03); sem falhas → Bom (RN02).
- *Porquê*: é o que está no M1. Com a regra antiga, o `gtfs/fraco-falhas-importantes.zip` (linhas, viagens e paragens
  inexistentes) ficava Aceitável; agora fica Fraco.
- *Onde*: `avaliacao/ClassificadorQualidade.java`.

**1.2 As gravidades têm os nomes do M1.**
- *Antes*: Bloqueante, **Erro** e Aviso. *Agora*: Bloqueante, **Importante** e Aviso (Tabela 26 do M1).
- Duas regras mudaram de gravidade para bater com o M1: paragem fora do território (V02) passa de Aviso a
  Importante ("Coordenadas fora da região" é o exemplo de Importante na Tabela 26); identificador repetido (K06)
  passa de Erro a Aviso (UC2.4, fluxo 2a: registos duplicados são Aviso). Acrescentou-se K08, horário repetido
  (Aviso), que é o exemplo do percurso do C1 no M2.
- *Onde*: `avaliacao/Falha.java` e `avaliacao/gtfs/Verificacao*.java`.

**1.3 Indicação para o NAP segundo a RN06.**
- *Antes*: indicado para o NAP quando a conformidade tinha 100 pontos.
- *Agora*: indicado só com selo Bom ou Aceitável (RN06). Fraco e Desatualizado são publicados, mas sem NAP, e o
  publicador é avisado.
- *Onde*: `ClassificadorQualidade.java`.

**1.4 Sexta dimensão: regularidade de envio (RN11).**
- *Antes*: a pontuação era a média de cinco dimensões.
- *Agora*: são seis, como na RN11. A regularidade vem do histórico do dataset: 100 se o envio anterior foi há 30
  dias ou menos (RN08), menos 25 por cada 30 dias de atraso. Conta para a pontuação, mas não é uma falha, por
  isso não mexe no selo.
- *Onde*: `ClassificadorQualidade.java`; `BaseDados.diasDesdeEnvioAnterior`.

**1.5 Calendário expirado: atualidade a 0.**
- *Antes*: um GTFS expirado ficava Desatualizado com 95 pontos, o que parecia contraditório.
- *Agora*: dados que já não estão em vigor têm atualidade 0; a pontuação desce para cerca de 83. O selo
  continua Desatualizado pela RN01.

**1.6 Licença do dataset (RN07, UC2.5 passo 2).**
- *Antes*: não era verificada.
- *Agora*: a ficha de cada dataset no Catálogo tem a licença; sem licença há uma falha Importante (F06). Para a
  demonstração há uma fonte nova, a Câmara Municipal de Guimarães (hoje `cm-guimaraes`, com a Rede Guimabus), com um dataset sem licença.
- *Onde*: `RotasValidacao.verificarLicenca`; tabela `catalogo` em `db/schema.sql`.

**1.7 Aviso preventivo quando o calendário está a expirar (RN10).**
- *Antes*: ficava só como Aviso no relatório. *Agora*: também avisa o publicador (UC5.0).
- *Onde*: `RotasClassificacao.java` e `Mensagens.FalhaDeQualidade.validadeAExpirar`.

**1.8 A classificação usa as mesmas regras com que o envio foi validado (RNF06).** Se as regras mudarem entre a
validação e a classificação, o resultado não muda. *Onde*: `BaseDados.regras(versao)`.

---

## 2. Robustez: uma falha não para o pipeline

**2.1 Falhas passageiras e permanentes.**
- *Antes*: todas as rotas usavam `breakOnFirstError`. Qualquer mensagem que falhasse sempre (JSON estragado,
  ficheiro que já não está no armazenamento, um validador que rebenta) voltava ao tópico para sempre e **parava
  todos os envios seguintes da mesma partição**. Isto ia contra o RNF19, a DC6 e a Tabela 30 do M2.
- *Agora*: cada rota tem um `doTry`/`doCatch` que separa os dois casos (`comum/ErrosPassageiros.java`):
  - **passageira** (base de dados, armazenamento ou outro nó em baixo): a mensagem volta ao tópico e é tratada
    quando o serviço voltar (RNF05). Foi isto que o `breakOnFirstError` sempre fez bem;
  - **permanente**, num envio que se consegue identificar: o envio é **rejeitado com a falha P01** ("não foi
    possível validar o ficheiro"), como qualquer rejeição (RN05), e o publicador é avisado. É o que tínhamos
    pensado para o C1: um problema com o ficheiro acaba num envio rejeitado;
  - **permanente**, numa mensagem que nem se consegue ler: vai para o tópico **`rejeitados`**, com o motivo,
    guardada 30 dias (M2, Tabela 28).
- *Onde*: `RotasValidacao`, `RotasClassificacao`, `RotasPublicacao`, `RotasAlertas`.

**2.2 Ficheiros grandes (RNF07: GTFS de 50 MB).**
- *Antes*: o ficheiro era convertido inteiro em texto e cada linha num mapa. Um GTFS de 52 MB, com 5 milhões de
  horários, **esgotava a memória mesmo com 2 GB** (o nó tinha 128 MB) e, pelo ponto anterior, encravava a
  partição.
- *Agora*: cada ficheiro é lido aos poucos, cada linha é guardada como um vetor e os valores repetidos são
  guardados uma vez. O mesmo GTFS de 52 MB valida-se em cerca de 17 segundos com cerca de 330 MB. O nó de
  validação passou a ter 768 MB, e o de receção 384 MB (recebe ficheiros até 100 MB). Um ZIP que, descomprimido,
  passe de 2 GB é rejeitado (P02), em vez de rebentar o nó.
- *Onde*: `avaliacao/gtfs/FeedGtfs.java`; `docker-compose.yml`.

**2.3 Alertas sem duplicados (UC5.1, fluxo 2a; desafio 4 da TP10).**
- *Antes*: uma mensagem repetida no tópico `falhas` criava outro alerta e outro email; o mesmo problema repetido
  avisava sempre.
- *Agora*: uma mensagem repetida não faz nada; o mesmo problema do mesmo dataset, com um alerta aberto há menos de
  24 horas, junta-se a esse alerta (conta as ocorrências), sem novo email, como diz o UC5.1.
- *Onde*: `BaseDados.registarAlerta`; tabelas `alertas` e `ocorrencias_alerta`.

**2.4 Receção: tamanho máximo, tentativas registadas e Kafka em baixo.**
- Ficheiro acima de 100 MB recusado com 413 (UC1.1, fluxo 4b).
- Todas as tentativas recusadas ficam registadas, com o motivo (RFT03; UC1.2 2a e UC1.3 2a): tabela
  `tentativas_recusadas`.
- *Antes*: se o Kafka não aceitasse a mensagem depois de o envio estar registado, o operador recebia 503, mas o
  envio ficava "em validação" para sempre. *Agora*: fica rejeitado, com o motivo, e o operador é avisado para
  repetir (UC1.4, fluxo 1a).
- *Onde*: `rececao/RotasRececao.java`.

**2.5 O catálogo não volta atrás.** Uma mensagem repetida de um envio antigo já não substitui o selo de um envio
mais recente do mesmo dataset. *Onde*: `BaseDados.atualizarCatalogo`.

---

## 3. Coerência com o M2

**3.1 F6 → F7 sem tópico, como no M2.**
- *Antes*: usava o tópico `pedidos-de-email`, que no M2 (Tabela 28) é do Gestor de contas e acessos (instruções
  de acesso de utilizadores novos); a Tabela 33 diz que F6 → F7 é "uma mensagem assíncrona dentro do nó de
  alertas, sem tópico".
- *Agora*: fila assíncrona em memória dentro do nó (`seda` do Camel). Se o registo do aviso falhar, repete com
  espera crescente (UC5.2, fluxo 2a).
- *Onde*: `alertas/RotasAlertas.java`.

**3.2 Publicação em dois passos e o estado "a aguardar metadados" (UC2.6.2).**
- *Antes*: uma só chamada ao CKAN, com uma ligação interna para o ficheiro (que o portal não conseguia abrir), e
  sem o estado "a aguardar metadados" do glossário do M2.
- *Agora*: (1) publica a nova versão, com a ligação pública para o ficheiro original (`/api/envios/{id}/ficheiro`);
  (2) atualiza os metadados com o selo, a pontuação e a indicação NAP. Se o portal falhar no passo 1, o envio
  fica "a aguardar publicação"; se falhar só no passo 2, "a aguardar metadados" (fluxo 3a). Só se repete o passo
  que falhou. O simulador do CKAN tem as duas ações e um interruptor só para os metadados.
- *Onde*: `publicacao/RotasPublicacao.java`, `ckan/RotasCkanSimulado.java`, `comum/EstadoEnvio.java`.

**3.3 Partições para a elasticidade do M2.**
- *Antes*: 6 partições, o que limitava o nó de validação a 6 réplicas úteis (cada partição é lida por uma só
  réplica). O M2 diz de 2 a 10.
- *Agora*: 12 partições. *Onde*: `docker-compose.yml`.

**3.4 Ordem no S1 (decisão mantida).** O "202 Aceite" continua a ser dado só depois de o Kafka confirmar a
mensagem `envioRegistado`. No diagrama S1 o 202 vem antes da mensagem 8; aqui vem logo depois, porque assim um
envio aceite nunca se perde (RNF05). O tempo de resposta continua abaixo dos 2 segundos (RNF17). É um
refinamento a explicar no relatório do M3.

---

**3.5 Uma fonte pode ter vários datasets, um por formato.**
- *Antes*: cada fonte estava ligada a um só dataset (`fontes.dataset`). Qualquer ficheiro da fonte ia para esse
  dataset, fosse qual fosse o formato: um CSV da TUB substituía o selo do GTFS da TUB, e a Câmara de Braga punha
  as paragens (GeoJSON) e a ocupação (CSV) no mesmo dataset, com o selo a saltar entre os dois.
- *Agora*: os datasets são registados com a fonte ({UC12.3.d}), cada um com o seu formato, na ficha do Catálogo
  de datasets (`catalogo.fonte`, `catalogo.formato`, um dataset por formato e fonte). A receção escolhe o dataset
  pelo formato do ficheiro; se a fonte não tiver dataset para esse formato, o envio é recusado à entrada (422) e
  a tentativa fica registada (RFT03). Cada dataset tem o seu selo. A Câmara de Braga tem agora dois datasets
  (na altura `cmb-paragens` em GeoJSON e `cmb-ocupacao` em CSV; ver 3.9).
- *Porquê*: no Portal MAP (CKAN) um publicador tem vários datasets, cada um com os seus metadados e o seu selo.
- *Onde*: `db/schema.sql`, `BaseDados.datasetDaFonte`, `RotasRececao.receber`, `BaseDados.listarFontes` e
  `listarCatalogo`; na interface, o ecrã de envio mostra os datasets da fonte escolhida.

**3.6 GeoJSON, CSV e KML passam pelas cinco verificações (UC2.1 a UC2.5).**
- *Antes*: só o GTFS era verificado nas cinco dimensões. O GeoJSON via só se era uma coleção com geometrias, o CSV
  só o número de colunas e o KML só se tinha elementos; as outras dimensões ficavam a 100.
- *Agora*: cada rota do DC3 faz as cinco verificações, com as regras do standard do seu formato (RFC 7946,
  RFC 4180, OGC KML 2.2): coordenadas dentro do território, horas e números válidos, validade dos dados (RN01,
  RN10), registos repetidos e conformidade com o standard. A tabela das regras está no README.
- *Porquê*: no M1 as cinco verificações (UC2.1 a UC2.5) aplicam-se a todos os envios; o DC3 só diz que cada
  formato tem a sua rota.
- *Onde*: `avaliacao/geojson/ValidadorGeoJson.java`, `avaliacao/csv/ValidadorCsv.java` e
  `avaliacao/kml/ValidadorKml.java` (um pacote por rota, como o `gtfs/`), com as regras partilhadas em
  `avaliacao/VerificacoesComuns.java`; testes em `OutrosFormatosTest`. Para haver um exemplo de
  KML, foi registado um dataset nesse formato (hoje os pontos de carregamento de Braga, ver 3.9).

**3.7 Os mesmos cinco casos de exemplo para cada formato.**
- *Antes*: quatro ficheiros GTFS (válido, com falhas, expirado, sem paragens) e um ficheiro de cada outro formato,
  todos soltos na pasta `exemplos/`.
- *Agora*: `exemplos/gtfs`, `geojson`, `csv` e `kml`, cada uma com `bom-tudo-certo`, `aceitavel-so-avisos`,
  `fraco-falhas-importantes`, `desatualizado-...` e `rejeitado-...` (um caso por selo, RN01 a RN05). O
  `exemplos/README.md` explica cada ficheiro e que fonte escolher para o enviar à mão. A página mostra-os num
  separador por formato e o `demo.sh` envia os cinco casos de cada formato.
- *Porquê*: demonstrar e testar todos os formatos da mesma maneira, também carregando os ficheiros à mão.

**3.8 Arrumação do projeto (sem mudar o comportamento).**
- Os ficheiros de exemplo existiam em dois sítios: `exemplos/` (usada pelo `demo.sh`) e uma cópia em
  `src/main/resources/exemplos/` (usada pela página). Agora há só `exemplos/`; o `pom.xml` copia-a para dentro dos
  jars e o `Dockerfile` inclui-a na compilação.
- O antigo `avaliacao/outros/ValidadoresSimples.java` foi dividido num validador por formato, em pacotes ao lado
  do `gtfs/`, para que a estrutura do código mostre o DC3 (uma rota por formato).
- O README tem um mapa da estrutura do projeto.
- Retirados o que já não era usado: dois métodos (`BaseDados.jaValidado`, `EstadoEnvio.finalizado`) e estilos e
  uma função antigos da página.

**3.9 As fontes passam a ser as organizações reais do Minho Access Point.**
- *Antes*: quatro fontes inventadas (TUB, AVIC, Câmara de Braga e Câmara de Guimarães), uma delas de Viana do
  Castelo, que nem pertence ao território do Pentágono Urbano.
- *Agora*: as seis organizações que publicam no MAP (Câmaras de Braga, Guimarães, Barcelos e Vila Nova de
  Famalicão, CIM do Ave e CIM do Cávado), com nove dos datasets que lá têm: as redes de transporte público
  (GTFS), os parques de estacionamento de Braga e as ciclovias de Famalicão (GeoJSON), os contadores de
  mobilidade de Guimarães (CSV) e os pontos de carregamento elétrico de Braga (KML). Os ficheiros de exemplo
  passaram a ter conteúdo coerente com o dataset para que são enviados; os casos e os selos são os mesmos.
- *Porquê*: a demonstração fica mais próxima do sistema real.
- *Onde*: `db/schema.sql` (fontes e catálogo), `exemplos/`, `demo.sh`, `carga.sh` e a página (siglas e cores
  das fontes, exemplos).
- *Na página*: cada fonte aparece com o seu logótipo real (`web/imagens/fonte-<id>.png`), e o "Selo atual por
  dataset" passou a estar agrupado por fonte, com um anel com a pontuação, o selo e a indicação NAP de cada dataset.

**3.10 A pontuação fica na faixa do selo (revisão da RN11).**
- *Antes*: a pontuação era só a média ponderada das seis dimensões. Como o selo segue a pior falha (RN01 a RN04),
  a pontuação podia contradizer o selo: a Rede Guimabus, só sem licença, tinha 96 pontos e selo Fraco, enquanto
  um ficheiro só com avisos podia ter 90 e selo Aceitável.
- *Agora*: o selo continua a ser decidido pelas RN01 a RN05, como no M1. Cada selo tem uma faixa de pontos sem
  sobreposições (por omissão Bom 90–100, Aceitável 70–89, Fraco 40–69, Desatualizado 20–39), e a média ponderada
  da RN11 coloca o dataset dentro da faixa do seu selo: pontuação = mínimo + média ÷ 100 × largura. A Guimabus
  passa a ter 68 e o ficheiro só com avisos 87.
- *Porquê*: um selo melhor tem sempre mais pontos do que um pior, e dentro do mesmo selo a pontuação continua a
  separar os datasets melhores dos piores. Fica alinhado com o UC11.3, que já pede critérios do selo coerentes.
- *Proposta de nova redação da RN11*: "A pontuação de qualidade (0 a 100) é obtida a partir da média ponderada das
  seis dimensões (...), que coloca o dataset dentro da faixa de pontos do seu selo. Por omissão, todas as
  dimensões têm o mesmo peso e as faixas são Bom 90–100, Aceitável 70–89, Fraco 40–69 e Desatualizado 20–39; os
  pesos e as faixas são configuráveis pelo Gestor do Pentágono (UC11.3)."
- *Onde*: `ClassificadorQualidade.java`, `RegrasQualidade.java`, `db/schema.sql` (colunas das faixas).

**3.11 A regularidade de envio passa a usar o histórico de envios.**
- *Antes*: só olhava para o intervalo entre este envio e o anterior (100 até 30 dias, menos 25 por cada 30 dias
  de atraso). Um único atraso deixava a regularidade em baixo, mesmo que todos os outros envios tivessem chegado
  a tempo.
- *Agora*: é a percentagem dos últimos 6 intervalos entre envios do dataset que ficaram dentro dos 30 dias da
  RN08 (primeiro envio: 100; 5 de 6 a tempo: 83). Continua a ser a sexta dimensão da RN11 e não mexe no selo,
  como no M1 (RN11, glossário, UC2.6.1 passo 3).
- *Porquê*: o UC2.6.1 diz que a regularidade é "obtida a partir do histórico de envios do dataset". A perda de
  pontos de dia para dia, sem envios novos, é do UC4.1 (tarefas periódicas, fora do C1).
- *Onde*: `ClassificadorQualidade.notaRegularidade`, `BaseDados.intervalosAteEnvio`.

**3.12 Ecrã de configuração das regras (UC11.2 e UC11.3).**
- *Antes*: as regras só se mudavam diretamente na base de dados.
- *Agora*: o ecrã **Regras de qualidade** (`/regras`, botão no cabeçalho do painel) explica o cálculo e deixa
  mudar os pesos das seis dimensões (RN11), os pontos perdidos por falha Importante e por Aviso, as faixas de cada
  selo e os prazos (RN08, RN10 e o número de envios da regularidade). Ao mudar um valor, mostra o efeito num
  exemplo e na pontuação atual de cada dataset (UC11.3, passo 3), e recusa valores incoerentes, por exemplo
  pesos que não somam 100 % ou faixas sobrepostas (UC11.3, fluxo 3a). Só guarda com a chave do Gestor do
  Pentágono (tabela `gestores`, RFT01 e RFT02); cada alteração é uma versão nova, registada com o nome e o motivo
  (RFT03), que só vale para os envios seguintes (RFT04). O histórico de versões fica visível no ecrã.
- *O que fica fixo*: a gravidade de cada regra de validação e a ordem dos selos (RN01 a RN05). As regras por tipo
  de dataset e os campos obrigatórios (UC11.1) e os critérios do tempo real (RN13) ficam de fora, com o resto do UC3.
- *Onde*: `web/RotasRegras.java`, `web/regras.html`, `BaseDados` (versões das regras e gestores).

**3.13 Ativar ou desativar uma regra de validação (UC11.4).**
- *Antes*: todas as regras de validação eram sempre verificadas.
- *Agora*: o ecrã de regras tem um primeiro passo, **Regras verificadas**, com as 63 regras por formato (GTFS,
  GeoJSON, CSV, KML), agrupadas por dimensão, com a gravidade e o número de datasets onde cada uma encontrou falhas
  no último envio. O Gestor do Pentágono desliga ou volta a ligar cada regra; a escolha entra na versão das regras
  (coluna `regras_desligadas`), com o mesmo registo e as mesmas regras de guardar do 3.12, e só vale para os envios
  seguintes (RFT04). A validação (F3) deixa de registar as falhas das regras desligadas, por isso o selo e a
  pontuação podem melhorar; o ecrã mostra antes de guardar que datasets mudariam de selo.
- *Fluxo 2a*: as regras obrigatórias têm cadeado e o servidor recusa desligá-las (422): as Bloqueantes, exigidas
  pelo standard do formato, e as que vêm de regras de negócio do M1 (A01 da RN01, A02 da RN10, F06 da RN07).
- *Simplificação*: o M1 fala na "lista de regras de um tipo de dataset"; aqui a lista é por formato, porque há um só
  conjunto de regras ativo para todos os tipos (ver "O que continua fora").
- *Onde*: `avaliacao/CatalogoRegras.java` (a lista das regras), `RegrasQualidade.verifica`/`soLigadas`,
  `RotasValidacao.acrescentar`, `web/RotasRegras.java` (catálogo e simulação), `web/regras.html`.

**3.14 Evolução de um dataset (UC4.3, UC6.2, UC7.2).**
- *Antes*: cada classificação ficava guardada (DC8), mas o painel só mostrava o selo atual e os últimos envios de
  todos os datasets misturados.
- *Agora*: cada dataset dos Selos atuais abre a sua evolução: a pontuação de cada envio sobre as faixas dos selos
  (rejeitados com ✕; uma linha marca a mudança de versão das regras, que explica uma pontuação diferente com o mesmo
  ficheiro, RFT04), a nota de cada dimensão ao longo do tempo, e a lista dos envios (os últimos 100), que abre o
  relatório de cada um. O relatório de um envio tem também um botão para a evolução do seu dataset.
- *Onde*: `BaseDados.historicoDataset`, `web/RotasWeb.java` (`GET /api/datasets/{dataset}/historico`), `web/index.html`.

**3.15 Indicadores por autoridade e por vertical (UC4.2, UC9.1, UC9.2).**
- *Antes*: só havia indicadores por dataset.
- *Agora*: o catálogo tem o vertical de cada dataset (os cinco do M1, Tabela 5: transporte rodoviário, mobilidade
  elétrica, estacionamento, mobilidade suave, monitorização; os contadores de Guimarães, que no portal do MAP não têm vertical, ficam na monitorização de mobilidade urbana). O ecrã **Autoridades** mostra, num período (7 dias,
  30 dias ou todo o histórico): a pontuação média da região; a classificação das autoridades pela pontuação média dos
  seus datasets, com a % de envios sem falhas, os envios rejeitados, o tempo médio de
  correção (de um envio rejeitado, Fraco ou Desatualizado até ao primeiro envio Bom ou Aceitável do mesmo dataset) e
  a evolução face ao período anterior (UC4.2, passo 4; UC9.1); e a tabela de cada autoridade em cada vertical, com
  "sem dados publicados" onde não há datasets (UC4.2 3a, UC9.2). Cada célula abre a evolução do dataset.
- *Simplificações*: o M1 manda agregar uma vez por dia (Temporizador) e guardar os indicadores no histórico; aqui
  são calculados quando o ecrã os pede, a partir das classificações já guardadas (o resultado é o mesmo). As
  autoridades são as seis fontes registadas na demonstração, não as nove do Pentágono, e não há perfis (RFT02).
- *Onde*: `db/schema.sql` (coluna `vertical`), `BaseDados.indicadoresAutoridades`, `web/RotasWeb.java`
  (`/autoridades`, `GET /api/autoridades`), `web/autoridades.html`.

**3.16 O publicador escolhe o dataset (UC1.1, UC1.2).**
- *Antes*: a receção escolhia o dataset pelo formato do ficheiro, e cada fonte só podia ter um dataset por formato.
- *Agora*: o ecrã de envio mostra os datasets da fonte escolhida, com o formato e o vertical de cada um, e o
  publicador escolhe o dataset que vai atualizar (como no M1, UC1.1 3a, onde o publicador indica o dataset). A API
  aceita o cabeçalho `X-Dataset`. A receção recusa (422) um ficheiro cujo formato não é o do dataset escolhido, ou um
  dataset de outra fonte. Uma fonte pode passar a ter vários datasets do mesmo formato (saiu a restrição
  `UNIQUE (fonte, formato)` do catálogo); sem `X-Dataset`, só se aceita o envio se a fonte tiver um único dataset
  desse formato.
- *Onde*: `rececao/RotasRececao.java`, `BaseDados.datasetsDaFonte`/`fonteEFormatoDoDataset`, `db/schema.sql`,
  `web/index.html`, `demo.sh`.

**3.17 Relatório de qualidade por operador (UC8.1, UC8.2; RF11).**
- *Antes*: não havia relatório por operador; só o relatório de cada envio.
- *Agora*: no ecrã **Autoridades**, cada autoridade tem um botão **Relatório**, que abre `/relatorio` com o operador
  e o período escolhidos (7, 30 ou 90 dias, ou desde o início). O relatório (UC8.1, passo 2) tem: a pontuação média
  dos datasets e a sua evolução face ao período anterior; os envios, a % sem falhas, os rejeitados, as falhas de
  transmissão (ficheiros recusados pela receção, da tabela `tentativas_recusadas`), os alertas e o tempo médio de
  correção; cada dataset com o selo, a pontuação e a evolução no período; um gráfico da pontuação de cada envio; as
  falhas mais frequentes (em quantos envios apareceu cada regra); os envios rejeitados, Fracos ou Desatualizados, com
  o motivo principal e quando foram corrigidos; e os alertas, resolvidos ou por resolver. Sem envios no período, o
  relatório diz que o operador não enviou dados (fluxo 2a). Cada relatório gerado fica guardado com um número
  (UC8.1, passo 4), com a versão das regras usada (UC8.2, passo 2). **Guardar em PDF** regista a exportação (UC8.2,
  passo 4; RFT03) e abre a impressão do browser, com uma folha A4 só com o relatório.
- *Simplificações*: o PDF é gerado pelo browser ("Guardar como PDF"), não pelo servidor, e não há exportação em
  CSV. O relatório mensal automático (fluxo 1a) precisa do Temporizador, que fica fora (como o UC5.3). Um alerta
  conta como resolvido quando chega um envio Bom ou Aceitável do mesmo dataset depois da última ocorrência.
- *Onde*: `db/schema.sql` (tabelas `relatorios` e `exportacoes_relatorio`), `BaseDados.relatorioAutoridade`,
  `guardarRelatorio`, `registarExportacao`, `web/RotasWeb.java` (`/relatorio`,
  `GET /api/autoridades/{fonte}/relatorio?dias=30`, `POST /api/relatorios/{numero}/exportacao`),
  `web/relatorio.html`, `web/autoridades.html`.

## 4. Outros

- **Docker**: os nós deixaram de partilhar o nome de imagem `mapq:m3`, que fazia o `docker compose up --build`
  falhar com "image already exists". Agora basta `docker compose up --build`.
- **Scripts no Windows**: o `.gitattributes` obriga os `.sh` a terem fim de linha Unix, para correrem no Git Bash.
  O `carga.sh` usava um serviço `kafka` que não existe (é `kafka-1`).
- **`demo.sh`**: novos passos para cada regra e cenário de falha (ver o README).
- **Interface web**: os comportamentos novos (estado "a aguardar metadados", gravidade Importante, dimensão
  regularidade, indicação NAP, tipos de aviso, exemplo sem licença, datasets de cada fonte) e um visual novo com
  as cores do MAP: o percurso do envio desenhado como uma estrada com paragens (os filtros F1, F3, F4 e F5), os
  tópicos Kafka nos troços e o desvio `falhas` para F6 e F7.
- **Testes**: novos testes para cada regra do selo, a regularidade, o NAP, a leitura do GTFS e as falhas
  passageiras e permanentes.

## O que continua fora (simplificações assumidas)

- Escalamento de alertas (UC5.3) e alerta de dataset sem envios há 30 dias (RN08): precisam do nó de tarefas
  periódicas, que é de outros cenários.
- Relatório mensal automático (UC8.1, fluxo 1a) e exportação em CSV (UC8.2): o relatório é pedido pelo técnico e
  exportado em PDF pela impressão do browser.
- Regras por tipo de dataset (UC1.3, passo 3): há um só conjunto de regras ativo.
- Email real por SMTP e HTTPS: simulados numa demonstração local.
