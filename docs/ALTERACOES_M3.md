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
- *Agora*: o ecrã de regras tem um primeiro passo, **Regras verificadas**, com as 66 regras por formato (GTFS,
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
  CSV. O relatório mensal automático (fluxo 1a) precisa do Temporizador, que fica fora (como o UC5.3).  O estado de
  cada alerta (por resolver ou resolvido) é o do UC7.3 (3.19).
- *Onde*: `db/schema.sql` (tabelas `relatorios` e `exportacoes_relatorio`), `BaseDados.relatorioAutoridade`,
  `guardarRelatorio`, `registarExportacao`, `web/RotasWeb.java` (`/relatorio`,
  `GET /api/autoridades/{fonte}/relatorio?dias=30`, `POST /api/relatorios/{numero}/exportacao`),
  `web/relatorio.html`, `web/autoridades.html`.

**3.18 Filtros no painel (UC7.1).**
- *Antes*: o painel mostrava sempre todos os datasets, envios e avisos.
- *Agora*: uma barra de filtros por cima dos selos atuais: **autoridade**, **vertical** e **selo** (Bom, Aceitável,
  Fraco, Desatualizado). Os filtros aplicam-se aos selos, aos envios recentes e aos alertas, mostram quantos datasets
  ficaram ("3 de 10 datasets") e ficam no endereço (`/?autoridade=cm-braga&vertical=…&selo=FRACO`), para se poder
  voltar ou partilhar. Sem resultados, o painel diz que não há datasets para esses filtros (fluxo 4a). Os números do
  percurso do envio (no topo) não são filtrados: dizem respeito ao pipeline.
- *Simplificações*: autoridade e operador são o mesmo filtro, porque no nosso modelo são a mesma fonte. O filtro de
  período está no ecrã Autoridades e no relatório (3.15, 3.17), onde há indicadores de um período; no painel, os
  selos são sempre os atuais. O fluxo 3a (técnico fixo na sua autoridade) precisa de perfis (RFT02), que ficam fora.
- *Onde*: `web/index.html`.

**3.19 Alertas por resolver e resolvidos (UC7.3).**
- *Antes*: os alertas ficavam sempre "abertos" e o painel só mostrava os emails enviados.
- *Agora*: um alerta fica **resolvido** quando chega um envio que já não tem o problema: um envio Bom ou Aceitável
  do mesmo dataset resolve os alertas de envio rejeitado, selo Fraco e selo Desatualizado; um envio com a validade em
  dia (sem as regras A01 e A02) resolve o de validade a expirar (RN10). Fica guardado quando e por que envio
  (colunas `resolvido_em` e `resolvido_por`), no momento em que esse envio é classificado (F4). O cartão **Alertas**
  do painel tem os separadores Por resolver, Resolvidos e Todos; cada alerta mostra o tipo, a gravidade, o dataset e
  a autoridade, o motivo, as ocorrências, o email enviado e há quanto tempo está aberto (a vermelho a partir de 7
  dias); os resolvidos dizem por que envio e com que selo. Carregar num alerta abre o relatório do envio que o
  abriu (passo 3). Sem alertas por resolver, o painel diz que não há problemas (fluxo 2a). Um problema que volta
  depois de resolvido abre um alerta novo. O relatório por operador (3.17) usa o mesmo estado.
- *Simplificações*: a coluna `escalado` existe, mas fica sempre falsa: o escalamento é do UC5.3, fora deste cenário.
- *Onde*: `db/schema.sql` (tabela `alertas`), `BaseDados.resolverAlertas`/`listarAlertas`,
  `avaliacao/RotasClassificacao.java`, `web/RotasWeb.java` (`GET /api/alertas`), `web/index.html`.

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

## 5. Calibração com dados reais do portal MAP

Os ficheiros de exemplo foram feitos à medida das regras. Para ver se as regras servem para dados reais, os
datasets do catálogo da demonstração são descarregados do portal MAP, uma autoridade de cada vez, e avaliados com
`ferramentas/Avaliar.java` (a F3 e a F4 sem Kafka nem base de dados, com as regras por omissão; ver o README).

**5.1 Câmara Municipal de Guimarães (11/12/2026).**

| Dataset | Ficheiro | Antes | Depois | O que se viu |
|---|---|---|---|---|
| Rede Guimabus (GTFS) | `xi_gmr_gtfs_complete.zip` (60 linhas, 1518 paragens, 2264 viagens, 81 mil horários) | Fraco 68 (só F06) | **Bom 100** | Feed muito limpo: todas as referências batem certo, horários por ordem, sem velocidades impossíveis, coordenadas na região. Validade até 31/12/2026 |
| Contadores de Mobilidade (CSV) | `contadores-de-mobilidade-de-guimaraes.csv` (79 medições de um contador, um dia) | Fraco 65 (S03 ×51, S08, F06) | **Fraco 68** (S08; S11 ×13) | 13 das 35 colunas sempre vazias (campos opcionais do modelo NGSI-LD); coluna `cumulativeNumValue` repetida |

Mudanças que resultaram:
- **S11 "coluna sem dados em nenhuma linha" (Aviso, CSV, nova).** Uma coluna vazia em todas as linhas é um campo
  opcional que não se usa: passa a dar um Aviso por coluna, em vez de uma S03 (Importante) em cada linha. A S03
  fica para o valor em falta numa coluna que tem valores noutras linhas. Os exemplos CSV dão o mesmo resultado.
- **S08 (coluna repetida) mantém-se Importante**: é um defeito real, que estraga a leitura do ficheiro.
- **Licenças reais no catálogo**: Guimabus `CC-BY` e Contadores `CC-BY-NC-2.0`, como no portal. As licenças dos
  outros datasets são valores da demonstração até serem confirmadas com os seus dados reais.

Observações que não deram regras (ficam como limitações):
- A licença dos Contadores é **não comercial** (CC BY-NC): tem licença, por isso passa a RN07, mas não é uma
  licença aberta e limita a reutilização que um NAP pretende. A RN07 só pede que haja licença.
- Um `numValue` negativo (-36, o contador reiniciou) e a morada guardada como dicionário Python em vez de JSON:
  só se apanham com regras próprias de cada tipo de dataset (UC1.3), que ficam fora.
- Num CSV de medições, a atualidade só se verifica se houver uma coluna de validade. Os Contadores não têm: a
  atualidade fica 100 mesmo que as medições fossem antigas. A idade da medição mais recente seria o critério certo.
- Os Contadores são atualizados de hora a hora (o portal vai buscar os dados à API da Câmara): a regularidade da
  RN08 (30 dias) foi pensada para datasets que mudam de semanas a meses.
- No GTFS, cada serviço do calendário tem a sua data de fim (na Guimabus, de 11/12 a 31/12). O MAP-Q usa a mais
  tardia, o último dia com viagens: um serviço que acaba não gera aviso enquanto houver outros em vigor.

**5.2 Câmara Municipal de V. N. de Famalicão (11/12/2026).**

| Dataset | Ficheiro | Resultado | O que se viu |
|---|---|---|---|
| Ciclovias (GeoJSON) | `shapfileciclovias.geojson` (12 ciclovias, cerca de 16,6 km) | **Fraco 68** (só F06) | Geometrias válidas e na região; coordenadas com altitude 0 (permitido no RFC 7946). Das 12 propriedades, 10 estão sempre a `null` (o ficheiro veio de um shapefile, campos `ogr_*`). **Sem licença no portal** |

- **A RN07 passa a ter um caso real**: as ciclovias não têm licença no portal, e o catálogo da demonstração fica
  igual. O exemplo "Dataset sem licença" passa a ser o das ciclovias (GeoJSON), em vez de um GTFS enviado para um
  dataset a que se tirava a licença; a CIM do Cávado volta a ter licença.
- **Um dataset abandonado não se vê no ficheiro.** As ciclovias deixaram de ser atualizadas em 2025, mas o ficheiro
  não tem data de validade: enviado hoje, o MAP-Q não sabe que o conteúdo é antigo. Só a RN08 (dataset sem envios há
  mais de 30 dias), verificada periodicamente pelo Temporizador (UC4.1), o apanharia; fica fora deste cenário.

**5.3 CIM do Ave (11/12/2026).**

| Dataset | Ficheiro | Antes | Depois | O que se viu |
|---|---|---|---|---|
| Rede de Transporte Público (GTFS, Ave Mobilidade) | `gtfs_ave_v9.13_20261103-2.zip` (15 MB; 96 linhas, 2000 viagens, 8469 paragens, 78 mil horários; validado em cerca de 5 s) | Fraco 68 (V02 ×96, mostradas 51) | **Fraco 68** (V07 ×9; K09) | Referências todas certas, horas por ordem. 96 paragens fora da caixa do Minho (Mondim e Cabeceiras de Basto, Ribeira de Pena, Vila Real, Porto): linhas intermunicipais reais. 9 troços impossíveis: 39 km em 2 s entre o Terminal Rodoviário de Guimarães e uma paragem na Póvoa de Varzim (linha 9208; a paragem está provavelmente trocada). 4674 das 8466 paragens sem viagens. Calendário até 31/12/2026 |

Mudanças que resultaram:
- **V02 (e G07, S10, M06) com margem**: a caixa da região do Minho passa a ter uma margem de cerca de 50 km
  (latitude 40,80 a 42,65; longitude -9,55 a -7,25). As linhas intermunicipais reais vão ao Porto e a Vila Real;
  a regra continua a apanhar os erros grosseiros (coordenadas trocadas, o ponto (0,0), Lisboa). O exemplo
  `gtfs/fraco-falhas-importantes.zip` tinha uma paragem no Porto como "fora do território": passou para Lisboa.
- **V07 "velocidade impossível entre paragens seguidas" (Importante, GTFS, nova)**. Um *troço* é o caminho entre
  duas paragens seguidas de uma viagem (uma viagem com 30 paragens tem 29 troços). O GTFS tem os dois dados de que a
  regra precisa: a posição de cada paragem (`stops.txt`) e a hora a que cada viagem passa em cada paragem
  (`stop_times.txt`). Para cada troço, a distância em linha reta entre as duas paragens a dividir pelo tempo entre as
  duas horas dá uma velocidade mínima (na estrada o caminho é mais comprido). Acima de 150 km/h, um autocarro não lá
  chega: a paragem está mal posicionada ou trocada, ou a hora está errada, e quem planeia a viagem vê horários
  absurdos. Exemplo real (viagem `9208_V1_0_12_0750`):

  | Paragem (seq.) | Hora | Posição |
  |---|---|---|
  | Guimarães, Terminal Rodoviário, Cais 2 (20) | 08:30:00 | 41,4413; -8,3021 |
  | Avenida Repatriamento dos Poveiros, Póvoa de Varzim (21) | 08:30:02 | 41,3884; -8,7698 |

  39,4 km em 2 segundos, cerca de 71 000 km/h: a viagem segue de Guimarães e a segunda paragem é, quase de certeza,
  outra (um código trocado). O mesmo salto repete-se em 9 viagens da linha 9208.

  *O tempo conta no mínimo 1 minuto.* Muitos operadores só têm horas exatas nas paragens principais e calculam as
  outras (interpolação), com segundos que não correspondem à realidade: por exemplo, Prazins Sta. Eufémia às
  17:48:00 e Lage às 17:48:08, 0,51 km em 8 s, dariam 228 km/h, quando o autocarro demora cerca de um minuto. Sem o
  mínimo, o Ave dava 193 troços acima de 150 km/h, quase todos assim; com o mínimo de 1 minuto, Lage dá 31 km/h e o
  salto para a Póvoa de Varzim continua a dar cerca de 2 360 km/h: ficam só os 9 erros reais. O validador oficial do
  GTFS tem uma verificação parecida (como aviso); aqui é Importante, pelo efeito nos horários.
- **K09 "paragens sem viagens" (Aviso, GTFS, nova)**: um só aviso por ficheiro, com o total e alguns exemplos.
- **Ficheiros grandes recusados com 413.** O servidor HTTP do Camel tem um limite próprio para o corpo dos pedidos,
  mais baixo do que os 100 MB do MAP-Q (UC1.1, fluxo 4b): o GTFS da CIM do Ave (15 MB) era recusado antes de chegar
  à receção. Os nós passam a configurar esse limite com o do MAP-Q (`camel.server.maxBodySize`, em
  `comum/Arranque.java`); os ficheiros grandes demais são recusados pela receção, com a mensagem dela. O painel
  passou também a mostrar o carregamento dos exemplos e os erros de envio que antes ficavam em silêncio.
- **Validação mais rápida.** No sistema, o GTFS do Ave levava 13 s a validar (bem dentro do RNF07, 5 minutos para
  50 MB), porque o leitor guardava em memória todos os ficheiros do ZIP, incluindo o `shapes.txt` (49 MB, mais de um
  milhão de linhas), as tarifas e o `transfers_ami.txt`, que nenhuma regra usa. Agora só lê os oito ficheiros que as
  regras usam; os outros só se descomprimem para contar o tamanho (limite contra ZIPs que rebentam). Com a ferramenta
  de avaliação, de 4,2 s para 1,4 s, com os mesmos resultados (`gtfs/FeedGtfs.java`).
- Licença real no catálogo: CC BY. A Guimabus e os ficheiros de exemplo dão o mesmo resultado que antes.

**5.4 CIM do Cávado (11/12/2026).** O portal tem dois GTFS para 2026, que são **complementares**: a rede está dividida
em dois lotes de concessão, cada um com o seu operador.

| Dataset | Ficheiro | Resultado | O que se viu |
|---|---|---|---|
| Lote 1 (Mov Cávado) | `gtfs_cav_9.4.2_20251120_l1.zip` (2,3 MB; 28 linhas, 559 viagens, 22 mil horários) | **Aceitável 89** (K09) | Sem referências partidas, velocidades impossíveis nem paragens longe da região |
| Lote 2 (Transdev & Avic Cávado) | `gtfs_cav_v9.4.1_20251120_l2.zip` (4,8 MB; 49 linhas, 678 viagens, 25 mil horários) | **Aceitável 89** (K09) | Igual |

- Os dois ficheiros não partilham linhas nem viagens; a base de paragens (8415), os calendários, as tarifas e os
  transbordos são iguais nos dois (uma base regional comum, quase igual à do Ave: daí o aviso K09, mais de 80 % das
  paragens sem viagens em cada lote). Validade: 01/12/2025 a 31/12/2026.
- **Dois datasets na mesma fonte, do mesmo formato** (`cim-cavado-lote1` e `cim-cavado-lote2`), em vez de juntar os
  ficheiros (o que obrigava a alterar os dados reais). É o caso para que serve a escolha do dataset (3.16): no
  envio, a CIM do Cávado mostra os dois lotes; sem `X-Dataset`, a receção recusa (422), porque não sabe qual é. O
  catálogo passa a ter 10 datasets. Licença real: CC BY nos dois.

**5.5 Câmara Municipal de Barcelos (11/12/2026).**

| Dataset | Ficheiro | Resultado | O que se viu |
|---|---|---|---|
| Rede de Transporte Público (GTFS, TUBA) | `11_gtfs_bcl_v4.4.1_20251120-tuba.zip` (6,9 MB; 60 linhas, 747 viagens, 29 mil horários) | **Aceitável 89** (K09) | Sem referências partidas, velocidades impossíveis nem paragens longe da região. A base de paragens, os calendários e as tarifas são os mesmos ficheiros da CIM do Cávado (a mesma base regional): 6781 das 8412 paragens sem viagens. Validade: 01/12/2025 a 31/12/2026 |

Não resultou nenhuma mudança nas regras. Licença real: CC BY.

**5.6 Câmara Municipal de Braga: estacionamento (11/12/2026).** No portal, o dataset de estacionamento de Braga tem
12 recursos (suportes de bicicletas, lugares de estacionamento, lugares para cargas e descargas, motociclos, pessoas
com deficiência, privativos, reservados, zonas e escalões…). Só 3 estão em GeoJSON; os outros só existem como ZIP
com um **Shapefile**.

| Recurso | Ficheiro | Resultado | O que se viu |
|---|---|---|---|
| Suportes de estacionamento de bicicletas (GeoJSON) | `suportes_estacion_bicicletas.geojson` (103 pontos) | **Aceitável 89** (G05, G08) | Coordenadas válidas e na região. Mistura suportes existentes (com código `PB0xx`, rua e freguesia) com 43 locais **planeados** ("Planeado - Fase 1/2"), quase sem atributos. A propriedade `id` está a `null` em 83 elementos e repete-se nos outros (1, 2, 3, 6 e 7 aparecem duas vezes: duas numerações). Última atualização: 2021 |
| Lugares de estacionamento (ZIP, Shapefile) | `lugares_estacionamento.zip` (2489 lugares, polígonos) | não avaliado | Formato que o MAP-Q não recebe (ver abaixo) |

- **Erro do validador corrigido (G05 e G08).** Um `id` a `null` contava como o identificador "null": os 83
  elementos sem id davam 82 falhas G08 ("o identificador null aparece repetido") e nenhum G05. Agora um `id` a
  `null` ou vazio não conta como identificador: os 5 ids realmente repetidos dão G08 e os elementos sem id nem nome
  dão G05 (Aviso). O resultado do selo não mudou (Aceitável), mas o relatório passou a dizer o que está mal.
- **Shapefile.** É o formato clássico dos SIG (Esri): um conjunto de ficheiros com o mesmo nome — `.shp` (as
  geometrias), `.shx` (o índice das geometrias), `.dbf` (a tabela de atributos, em dBase), `.prj` (o sistema de
  coordenadas), `.cpg` (a codificação do texto) e, neste ZIP, também `.qix` e `.qpj` (índice espacial e projeção do
  QGIS) e um `.dbf~` (cópia de segurança, lixo). O ZIP de Braga tem 2489 lugares como polígonos, com o código do
  lugar, o tipo, a rua, a freguesia e a data de atualização (2016–2017); um código repete-se (`LE000589`) e as
  colunas `id` e `Foto` estão sempre vazias. As coordenadas estão no sistema **Datum 73 / Hayford-Gauss IPCC**
  (antigo sistema português, em metros), não em latitude e longitude (WGS84). O MAP-Q não recebe Shapefile (o M1
  fixa GTFS, GeoJSON, CSV e KML): validá-lo pedia um leitor de dBase e de geometrias e a conversão de coordenadas
  para WGS84. Fica como limitação; o envio de um destes ZIP é recusado à entrada (formato não aceite).
- **Um dataset, muitos recursos.** No MAP-Q cada envio é um ficheiro de um dataset; no portal, um dataset pode ter
  vários recursos. Para o estacionamento de Braga, cada recurso teria de ser um dataset próprio no catálogo (como
  os dois lotes da CIM do Cávado), ou o publicador escolheria qual enviar. Na demonstração, o dataset
  `braga-estacionamento` (agora "Estacionamento de Braga", licença real CC BY) recebe os suportes de bicicletas.

**5.7 Câmara Municipal de Braga: pontos de carregamento e KML (11/12/2026).** O recurso KML dos pontos de
carregamento elétrico não se conseguiu descarregar do portal. O único outro KML de Braga no MAP está no dataset da
Rede de Transporte Público (`geoeub.kml`):

| Recurso | Ficheiro | Resultado | O que se viu |
|---|---|---|---|
| KML do dataset Rede de Transporte Público de Braga | `geoeub.kml` (63 linhas) | **Bom 100** | Não é uma rede de transportes: são 63 troços de ruas do centro (Av. Central, Praça do Município, Campo das Hortas, Rua dos Chãos…), cada um só com o nome e o traçado (`LineString`), sem descrição nem atributos. Os nomes têm o estilo de um regulamento ("desde a Praça… até à Rua…"), o que sugere as ruas de estacionamento tarifado; o ficheiro não o diz |

- **O que é um KML.** Formato XML do Google Earth para desenhar elementos num mapa: cada `Placemark` tem um nome, um
  estilo e uma geometria (ponto, linha ou área). Ao contrário do GTFS, não tem paragens, linhas, horários nem
  calendário, por isso este ficheiro não substitui o GTFS da rede.
- **Dois limites do MAP-Q que este ficheiro mostra.** (1) O MAP-Q avalia a qualidade do ficheiro, não se o
  conteúdo corresponde ao dataset: um ficheiro bem formado no dataset errado recebe Bom. (2) O validador de KML
  verifica geometria, coordenadas, região e nome; a falta de descrição e de atributos não é penalizada.
- **Na demonstração.** `braga-carregamento` continua com os KML de demonstração (`exemplos/kml/`). Para que o
  grupo "Reais" do painel tenha um exemplo de cada formato, inclui o `fraco-falhas-importantes.kml`, identificado
  como **não real** (Fraco, 67: posto em Lisboa, M06; posto sem geometria, M03). O `geoeub.kml` não foi
  acrescentado aos exemplos.

**5.8 Câmara Municipal de Braga: Rede TUB (11/12/2026).** GTFS dos Transportes Urbanos de Braga
(`tub_2026_1.zip`, 1,8 MB; 80 linhas, 3645 viagens, 1999 paragens; licença CC BY). É o único dado real que dá
**Desatualizado**, o que mostra a RN01 com um caso verdadeiro.

| Regra | Gravidade | O que se viu |
|---|---|---|
| A01 | Importante | Todos os serviços do `calendar.txt` vão de 11/05/2026 a **12/10/2026**. A 11/12/2026 o feed tem dois meses de atraso: o portal ainda não tem o horário seguinte. Selo **Desatualizado, 35** (faixa 20–39) |
| V07 | Importante | 2 viagens da linha 501 (501_18 e 501_19): Monte Soeiro → Estádio, 2,9 km em 65 s (cerca de 160 km/h). Todas as paragens desta viagem estão separadas por exatamente 65 s: as horas foram **interpoladas** (repartidas por igual) e não refletem o tempo real. Num troço longo e sem paragens isso dá uma velocidade impossível. É o mesmo tipo de problema da CIM do Ave (5.3) |
| K09 | Aviso | 114 de 1999 paragens não são usadas por nenhuma viagem |
| F03 | Aviso | Falta o `feed_info.txt` (publicador, versão e validade do feed) |

- **Exceções antigas no calendário.** O `calendar_dates.txt` só tem exceções (feriados) de 2012 a 2019, todas
  fora do período de validade; não há feriados de 2026. O MAP-Q não tem regra para isto (as exceções são
  opcionais e válidas). Fica registado como observação.
- **Ficheiros não lidos.** O feed tem `shapes.txt` (3,4 MB, o traçado das linhas) e as tarifas
  (`fare_attributes.txt`, `fare_rules.txt`), que o MAP-Q não verifica (ver 5.3).
- **Na demonstração.** `braga-rede-tp` passa a ter a licença real (CC BY). O ficheiro está em
  `exemplos/reais/braga-tub.zip`, no grupo "Reais" do painel e no `demo.sh`, enviado depois dos exemplos de Braga:
  o último selo do dataset fica Desatualizado.

## 6. Guião do M3: os filters só comunicam por tópicos

O guião do M3 pede que cada filter seja uma rota autónoma, que os filters só comuniquem por tópicos Kafka ("uma rota
não chama outra diretamente nem lê o que outra escreveu na base de dados") e que nenhum repositório seja escrito
por dois filters. Três pontos do protótipo não cumpriam isto e foram corrigidos.

### 6.1 A F4 recebe as falhas na mensagem
- *Antes*: a F3 gravava as falhas e a F4 ia buscá-las à base de dados (`BaseDados.falhasDoEnvio`); a F4 lia também
  o Arquivo de envios para calcular a regularidade (`intervalosAteEnvio`). A base de dados servia de canal entre
  filters (anti-padrão).
- *Agora*: `validacaoConcluida` passa à versão 2 e leva as regras que falharam (`regrasEmFalha`: regra, dimensão,
  gravidade, número de ocorrências e um exemplo), o instante da receção e os intervalos da regularidade. Chega
  porque a pontuação conta regras e não ocorrências (RN11); as ocorrências completas, com ficheiro e linha, ficam nos
  Resultados de qualidade para o relatório do envio. Os intervalos são calculados pela F1, dona do Arquivo de
  envios, e seguem em `envioRegistado` (versão 2). Uma mensagem da versão 1 vai para o tópico `rejeitados`.
- *Onde*: `Mensagens` (`EnvioRegistado`, `RegraEmFalha`, `ValidacaoConcluida`), `RotasRececao.receber`,
  `RotasValidacao.regrasEmFalha`, `RotasClassificacao.classificar`. Teste: `FiltrosMensagensTest`.

### 6.2 A resolução dos alertas passa para a F6
- *Antes*: a F6 abria os alertas e a F4 resolvia-os, escrevendo diretamente no Registo de alertas.
- *Agora*: a F4 publica no tópico `falhas` uma mensagem `resolucaoDeAlertas` com os tipos de problema que o envio já
  não tem, e é a F6 que resolve os alertas. Só a F6 escreve no Registo de alertas. Para saber que alertas são
  anteriores ao envio sem ir ao Arquivo de envios, o instante da receção segue nas mensagens (`falhaDeQualidade`
  versão 3) e fica no alerta (coluna `envio_recebido_em`).
- *Onde*: `Mensagens.ResolucaoDeAlertas`, `RotasClassificacao`, `RotasAlertas.gerarAlerta`,
  `BaseDados.registarAlerta`/`resolverAlertas`, `db/schema.sql`.

### 6.3 Entre a F6 e a F7 há um tópico
- *Antes*: a F6 passava o alerta à F7 por uma fila em memória do Camel (`seda:avisar`), como na Tabela 33 do M2.
- *Agora*: a F6 escreve `alertaAberto` no tópico `avisos` e a F7 lê-o com o seu grupo de consumidores
  (`mapq-notificacao`). A F7 passa a ser um filter autónomo, e um aviso já não se perde se o nó de alertas parar
  entre o registo do alerta e o aviso. A F7 é idempotente pelo alerta: uma mensagem repetida não volta a avisar.
- *Onde*: `Mensagens.AlertaAberto`, `Topicos.AVISOS`, `RotasAlertas`, `BaseDados.registarAvisos`,
  `docker-compose.yml` (tópico `avisos`).

É preciso recriar a base de dados (`docker compose down -v`) por causa da coluna nova.

## 7. Guião do M3: o que o protótipo tem de mostrar

### 7.1 Tópicos, períodos e limites fora do código
- *Antes*: os nomes dos tópicos e as esperas estavam em constantes no código.
- *Agora*: cada filter lê os tópicos de entrada e de saída de variáveis de ambiente (`TOPICO_F4_SAIDA`, etc.), e as
  esperas e o número de mensagens lidas de cada vez também. Os valores do M2 ficam como omissão. Mudar o caminho de
  uma mensagem passa a ser só configuração, e é isso que o teste de recombinação usa.
- *Onde*: `Topicos.topico`/`rejeitados`, as classes `Rotas*`, `ErrosPassageiros`, `docker-compose.yml` (`x-mapq`).

### 7.2 Teste de recombinação
- Filter novo F8 Auditar (`auditoria/RotasAuditoria`, `NoAuditoria`), entre a F4 e a F5. Entra e sai só por
  configuração (`docker-compose.recombinar.yml`); o `recombinar.sh` mostra o pipeline com e sem a F8 e o diff do
  commit que a acrescentou, que não toca em nenhum filter existente.

### 7.3 Rastreabilidade nos registos
- Todos os registos de um envio levam o seu identificador; `seguir.sh <id>` junta as linhas de todos os serviços
  por ordem de tempo, com o tempo desde a receção, sem os pedidos HTTP do balanceador. As linhas da F6, F7 e F8
  passam a começar pelo nome do filter, como as das outras rotas.

### 7.4 Testes automáticos por filter
- Testes das rotas de cada filter com mensagens válidas e inválidas (`src/test/java/pt/uminho/mapq/rotas`). As
  classes `BaseDados` e `ClienteEstadoEnvio` deixaram de ser `final`, para os testes as poderem substituir.

### 7.5 Número do envio e lista do painel
- *Antes*: o número curto do envio (#12) era dado pelo browser, a contar dos 40 envios que a lista mostrava; ao
  recarregar a página, o mesmo envio podia ter outro número. A lista e os indicadores do painel só contavam os 40
  envios mais recentes.
- *Agora*: o número é dado pela base de dados quando o envio chega (coluna `numero` da tabela `envios`) e é o mesmo
  em todos os ecrãs. Os indicadores contam todos os envios (`/api/resumo-envios`), e a lista tem um botão "Ver
  mais" que junta 40 envios de cada vez.
- *Onde*: `db/schema.sql`, `BaseDados.listarEnvios`/`numerosDosEnvios`/`resumoDosEnvios`, `RotasWeb`,
  `web/index.html`. É preciso recriar a base de dados (`docker compose down -v`).

## 8. Depois da apresentação: prazo para publicar

### 8.1 A F5 cancela a publicação quando o portal não responde a tempo
- *Antes*: com o Portal MAP em baixo, a F5 voltava a tentar sem limite (esperas de 2 s a 30 s). Um portal em baixo
  durante dias deixava o envio preso para sempre, com os envios seguintes da mesma partição parados atrás dele, e
  ninguém era avisado.
- *Agora*: as novas tentativas têm um prazo, `PUBLICACAO_PRAZO_MS` (por omissão 1 hora), contado desde a
  classificação do envio. Passado o prazo, a F5 cancela a publicação: o envio passa ao estado novo
  *publicação cancelada*; a mensagem original vai para o tópico `rejeitados`, com o motivo, para se poder publicar
  mais tarde sem nova validação; e a F5 escreve uma falha `PUBLICACAO_CANCELADA` no tópico `falhas`, para a F6
  abrir um alerta e a F7 avisar o publicador de que tem de voltar a enviar. A validação e o selo ficam registados.
  Como o prazo conta desde a classificação, os envios que esperavam na fila atrás de um envio preso e já passaram
  o prazo são cancelados logo depois da primeira tentativa falhada, sem esperarem cada um mais uma hora. Quando um
  envio do dataset é publicado, a F5 pede à F6 que resolva o alerta (mensagem `resolucaoDeAlertas`).
- Uma falha ao marcar o envio como publicado (o Gestor do estado, dentro do MAP-Q) continua a repetir-se sempre:
  nesse ponto o envio já está no portal e não deve ser cancelado.
- O Kafka espera pelo consumidor da F5 o prazo e mais 5 minutos (`maxPollIntervalMs`), para não passar a mensagem a
  outra réplica enquanto a primeira ainda está a tentar.
- *Onde*: `RotasPublicacao` (`retryWhile` com o prazo, `cancelar`), `EstadoEnvio.PUBLICACAO_CANCELADA`,
  `Mensagens` (`prontoAPublicar` passa à versão 2, com `recebidoEm`; problema `PUBLICACAO_CANCELADA`;
  `ResolucaoDeAlertas.publicado`), `RotasAlertas` (texto do aviso), `web/index.html` e `web/relatorio.html`,
  `docker-compose.yml` (`PUBLICACAO_PRAZO_MS`, `TOPICO_F5_FALHAS`), dois testes novos da F5 e o script `prazo.sh`,
  que mostra o caso completo com um prazo de 1 minuto.

## O que continua fora (simplificações assumidas)

- Escalamento de alertas (UC5.3) e alerta de dataset sem envios há 30 dias (RN08): precisam do nó de tarefas
  periódicas, que é de outros cenários.
- Relatório mensal automático (UC8.1, fluxo 1a) e exportação em CSV (UC8.2): o relatório é pedido pelo técnico e
  exportado em PDF pela impressão do browser.
- Shapefile (formato dos SIG; Braga publica a maior parte do estacionamento só assim): não é um dos formatos do M1.
- Ficheiros opcionais do GTFS (`shapes.txt`, tarifas, `frequencies.txt`, `transfers.txt` e ficheiros próprios do
  operador): só se conta o tamanho, sem regras. As regras cobrem os dados essenciais para planear uma viagem
  (linhas, viagens, horários, paragens e calendário); uma melhoria possível seria verificar os traçados (viagem com
  `shape_id` inexistente; coordenadas dos traçados), lendo o `shapes.txt` ponto a ponto.
- Regras por tipo de dataset (UC1.3, passo 3): há um só conjunto de regras ativo.
- Email real por SMTP e HTTPS: simulados numa demonstração local.
