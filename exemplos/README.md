# Ficheiros de exemplo

Os mesmos cinco casos para cada formato, um por selo. Servem para a demonstração (botões "Exemplos para a
demonstração" da página e `demo.sh`) e para testar à mão: arraste o ficheiro para a página, depois de escolher a
fonte indicada.

Cada formato vai para a sua rota de validação (DC3) e passa pelas cinco verificações (UC2.1 a UC2.5). As regras de
cada formato estão no README principal.

As fontes e os datasets são os do Minho Access Point; o conteúdo dos ficheiros (parques, contadores, postos,
horários) é inventado para a demonstração.

| Caso | Selo esperado | O que tem |
|------|---------------|-----------|
| `bom-tudo-certo` | Bom (100), indicado para o NAP | Nenhuma falha (RN02) |
| `aceitavel-so-avisos` | Aceitável, indicado para o NAP | Só falhas de Aviso (RN03) |
| `fraco-falhas-importantes` | Fraco, sem NAP, publicador avisado | Falhas Importantes (RN04) |
| `desatualizado-...-expirado/expirada` | Desatualizado, sem NAP, publicador avisado | A validade dos dados já passou (RN01) |
| `rejeitado-...` | Rejeitado: não é publicado | Uma falha Bloqueante (RN05) |

## Por formato

| Pasta | Fonte a escolher | Dataset | Ficheiros e falhas que cada um tem |
|-------|------------------|---------|------------------------------------|
| `gtfs/` | Câmara de Braga | `braga-rede-tp` (Rede de Transporte Público de Braga) | `aceitavel-so-avisos.zip`: horário repetido (K08) e sem `feed_info.txt` (F03) · `fraco-falhas-importantes.zip`: paragem em Lisboa, longe do território (V02), horas inválidas (V04), referências a linhas, viagens e paragens que não existem (K01, K03, K04) · `desatualizado-calendario-expirado.zip`: o calendário acabou a 30/06/2026 (A01; na demonstração é enviado pela CIM do Ave) · `rejeitado-sem-paragens.zip`: falta o `stops.txt` (C02) |
| `geojson/` | Câmara de Braga | `braga-estacionamento` (Parques de Estacionamento) | `aceitavel-so-avisos`: parque repetido (G08, G09) · `fraco-falhas-importantes`: parque em Lisboa, fora do território (G07), e elemento sem geometria (G04) · `desatualizado-validade-expirada`: `valido_ate` 30/06/2026 (A01) · `rejeitado-sem-elementos`: coleção vazia (G03) |
| `csv/` | Câmara de Guimarães | `guimaraes-contadores` (Contadores de Mobilidade) | `aceitavel-so-avisos`: contagem repetida (S07) · `fraco-falhas-importantes`: hora 25:70 (S04), valor em falta (S03) e linha com colunas a menos (S02) · `desatualizado-validade-expirada`: `valido_ate` 30/06/2026 (A01) · `rejeitado-sem-dados`: só o cabeçalho (S01) |
| `kml/` | Câmara de Braga | `braga-carregamento` (Pontos de Carregamento Elétrico) | `aceitavel-so-avisos`: posto sem nome (M04) · `fraco-falhas-importantes`: posto em Lisboa (M06) e posto sem geometria (M03) · `desatualizado-validade-expirada`: `TimeSpan/end` 30/06/2026 (A01) · `rejeitado-sem-elementos`: nenhum Placemark (M02) |

## Casos especiais

- **Dataset sem licença (RN07) e linhas em GeoJSON**: `geojson/ciclovias-famalicao.geojson`, enviado pela **Câmara de Famalicão** (dataset
  `famalicao-ciclovias`): ciclovias como `LineString`, sem falhas no ficheiro; como o dataset não tem licença no
  portal (nem no catálogo da demonstração), dá a falha F06 e selo Fraco (RN07).
- **Formato sem dataset**: `csv/bom-tudo-certo.csv` enviado pela fonte **CIM do Cávado**, que só tem datasets GTFS (os
  lotes 1 e 2): é recusado logo à entrada (422) e a tentativa fica registada (RFT03). Um GTFS enviado pela CIM do
  Cávado sem dizer o dataset (`X-Dataset`) também é recusado, porque a fonte tem dois datasets GTFS.
- As datas de validade dos ficheiros "tudo certo" vão até 2027; depois disso, passam a dar Desatualizado.

## reais/

Dados reais descarregados do portal MAP (Guimarães: Rede Guimabus em GTFS e Contadores de Mobilidade em CSV;
Famalicão: Ciclovias em GeoJSON; CIM do Ave: Rede de Transporte Público em GTFS; CIM do Cávado: os dois lotes em GTFS; Barcelos: a rede TUBA em GTFS; Braga: os suportes de estacionamento de bicicletas em GeoJSON),
sem alterações, para ver como o MAP-Q se porta com o que existe de facto. Origem, licenças e resultado esperado
em `reais/LEIAME.md`.
