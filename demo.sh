#!/usr/bin/env bash
# Demonstração do C1 no MAP-Q (M3). Requer: o sistema a correr (docker compose up --build), curl e, de
# preferência, jq. Corre no Git Bash (Windows), Linux ou macOS, dentro da pasta do projeto.
# Cada passo corresponde a um diagrama de sequência ou a uma regra do M1/M2.
set -euo pipefail

API=${API:-http://localhost:8081}
CKAN=${CKAN:-http://localhost:8090}
DIR="$(cd "$(dirname "$0")" && pwd)/exemplos"
JQ=$(command -v jq || echo cat)

titulo() { printf '\n\033[1;32m== %s\033[0m\n' "$1"; }
nota() { printf '\033[2m%s\033[0m\n' "$1"; }

# envia um ficheiro como a fonte indicada; mostra a resposta e o tempo até ela (RNF17: menos de 2 s)
enviar() {
  local fonte=$1 chave=$2 ficheiro=$3 dataset=${4:-}
  curl -s -w '\n(resposta em %{time_total} s, HTTP %{http_code})\n' -X POST "$API/api/envios" \
    -H "X-Fonte: $fonte" -H "X-Chave: $chave" -H "X-Nome-Ficheiro: $(basename "$ficheiro")" ${dataset:+-H "X-Dataset: $dataset"} \
    -H "Content-Type: application/octet-stream" --data-binary @"$ficheiro"
}

id_de() { sed -n 's/.*"id":"\([^"]*\)".*/\1/p' | head -1; }
estado_de() { curl -s "$API/api/envios/$1" | sed -n 's/.*"estado":"\([^"]*\)".*/\1/p' | head -1; }
resumo() {
  local r; r=$(curl -s "$API/api/envios/$1")
  echo "  estado: $(echo "$r" | sed -n 's/.*"estado":"\([^"]*\)".*/\1/p' | head -1)"
  echo "  $(echo "$r" | grep -o '"selo":"[A-Z]*"\|"pontuacao":[0-9]*\|"indicacaoNap":[a-z]*' | tr '\n' ' ')"
}
esperar() { sleep "${1:-4}"; }

# espera até o envio chegar a um estado (no máximo N vezes 5 s)
esperar_estado() {
  local id=$1 alvo=$2 n=${3:-12}
  for _ in $(seq 1 "$n"); do
    local e; e=$(estado_de "$id")
    echo "  $e"
    [[ "$e" == "$alvo" ]] && return 0
    sleep 5
  done
}

# MSYS_NO_PATHCONV=1: no Git Bash (Windows), não converter os caminhos de dentro dos contentores (/opt/kafka/...)
psql_mapq() { MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U mapq -d mapq -c "$1" 2>/dev/null || nota "(corra na pasta do docker-compose.yml para ver a base de dados)"; }

titulo "S1/S2 — GTFS válido: 202 Aceite logo; selo Bom e indicação NAP (RN02, RN06)"
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/bom-tudo-certo.zip"); echo "$R"; ID1=$(echo "$R" | id_de)
esperar; resumo "$ID1"

titulo "RN05 — GTFS sem stops.txt: falha Bloqueante, rejeitado e publicador avisado"
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/rejeitado-sem-paragens.zip"); echo "$R"; ID2=$(echo "$R" | id_de)
esperar; resumo "$ID2"

titulo "UC5.1 2a — o mesmo problema outra vez: junta-se ao alerta aberto, sem novo email"
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/rejeitado-sem-paragens.zip"); ID2b=$(echo "$R" | id_de)
esperar; resumo "$ID2b"

titulo "RN04 — GTFS com falhas Importantes: publicado com selo Fraco, sem NAP, publicador avisado (RN06)"
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/fraco-falhas-importantes.zip"); echo "$R"; ID3=$(echo "$R" | id_de)
esperar; resumo "$ID3"

titulo "RN03 — GTFS só com Avisos (horário repetido, sem feed_info.txt): selo Aceitável, indicado para o NAP"
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/aceitavel-so-avisos.zip"); echo "$R"; IDA=$(echo "$R" | id_de)
esperar; resumo "$IDA"

titulo "RN01 — calendário expirado: publicado com selo Desatualizado e aviso (RN06)"
R=$(enviar cim-ave demo-cim-ave "$DIR/gtfs/desatualizado-calendario-expirado.zip"); echo "$R"; ID4=$(echo "$R" | id_de)
esperar; resumo "$ID4"

titulo "RN07 — dataset sem licença nos metadados (Ciclovias de Famalicão, como no portal): falha Importante de conformidade, selo Fraco"
R=$(enviar cm-famalicao demo-cm-famalicao "$DIR/geojson/ciclovias-famalicao.geojson"); echo "$R"; ID5=$(echo "$R" | id_de)
esperar; resumo "$ID5"

titulo "S3 — o Portal MAP cai: o envio fica \"a aguardar publicação\"; a validação continua (RNF19)"
curl -s -X POST "$CKAN/simulador/disponivel?valor=false"; echo
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/bom-tudo-certo.zip"); ID6=$(echo "$R" | id_de)
R=$(enviar cm-barcelos demo-cm-barcelos "$DIR/gtfs/bom-tudo-certo.zip"); ID7=$(echo "$R" | id_de)
esperar 8
echo "envio 6: $(estado_de "$ID6")   (validado e classificado; aguarda o portal)"
echo "envio 7: $(estado_de "$ID7")   (validado e classificado; espera a sua vez no tópico prontos-a-publicar)"

titulo "S3 — o Portal MAP volta: as publicações pendentes seguem sozinhas (DC7, RNF05)"
curl -s -X POST "$CKAN/simulador/disponivel?valor=true"; echo
nota "(a próxima tentativa pode demorar até 30 s, por causa da espera crescente da DC7)"
esperar_estado "$ID6" "publicado" 12
esperar_estado "$ID7" "publicado" 12

titulo "UC2.6.2 3a — o portal publica a versão mas falha nos metadados: \"a aguardar metadados\""
curl -s -X POST "$CKAN/simulador/metadados?valor=false"; echo
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/bom-tudo-certo.zip"); ID8=$(echo "$R" | id_de)
esperar 8
echo "envio 8: $(estado_de "$ID8")"
curl -s -X POST "$CKAN/simulador/metadados?valor=true"; echo
esperar_estado "$ID8" "publicado" 12

titulo "RNF19, DC6 — uma mensagem estragada no tópico envios vai para os rejeitados e não para o pipeline"
printf 'braga-rede-tp:isto nao e json\n' | MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server kafka-1:9092 --topic envios --property parse.key=true --property key.separator=: \
  || nota "(corra na pasta do docker-compose.yml para escrever no Kafka)"
R=$(enviar cm-braga demo-cm-braga "$DIR/gtfs/bom-tudo-certo.zip"); ID9=$(echo "$R" | id_de)
nota "O envio seguinte, na mesma partição (dataset braga-rede-tp), é validado e publicado normalmente:"
esperar_estado "$ID9" "publicado" 8
echo "No tópico rejeitados, com o motivo (guardado 30 dias):"
MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka-1:9092 \
  --topic rejeitados --from-beginning --timeout-ms 5000 2>/dev/null | tail -3 || true

titulo "RFT03 — tentativas recusadas ficam registadas (fonte desconhecida, formato não suportado, formato sem dataset)"
enviar intrusa errada "$DIR/gtfs/bom-tudo-certo.zip"
printf 'isto não é um formato aceite' > "${TMPDIR:-/tmp}/mapq-texto.bin"
enviar cm-braga demo-cm-braga "${TMPDIR:-/tmp}/mapq-texto.bin"
nota "Um CSV enviado para um dataset GTFS da CIM do Cávado é recusado à entrada (422), sem estragar o selo do cim-cavado-lote1"
enviar cim-cavado demo-cim-cavado "$DIR/csv/bom-tudo-certo.csv" cim-cavado-lote1
nota "A CIM do Cávado tem dois datasets GTFS (lote 1 e lote 2): sem X-Dataset, a receção não sabe qual é e recusa (422)"
enviar cim-cavado demo-cim-cavado "$DIR/gtfs/bom-tudo-certo.zip"
psql_mapq "SELECT fonte, nome_ficheiro, codigo_http, motivo FROM tentativas_recusadas ORDER BY id"

titulo "Outros formatos: rota própria de cada formato (DC3), com as mesmas cinco verificações e os mesmos cinco casos"
nota "GeoJSON: Estacionamento de Braga; CSV: Contadores de Mobilidade de Guimarães; KML: Pontos de Carregamento de Braga"
for caso in rejeitado-sem-elementos desatualizado-validade-expirada fraco-falhas-importantes aceitavel-so-avisos bom-tudo-certo; do
  enviar cm-braga demo-cm-braga "$DIR/geojson/$caso.geojson" | head -1
done
for caso in rejeitado-sem-dados desatualizado-validade-expirada fraco-falhas-importantes aceitavel-so-avisos bom-tudo-certo; do
  enviar cm-guimaraes demo-cm-guimaraes "$DIR/csv/$caso.csv" | head -1
done
for caso in rejeitado-sem-elementos desatualizado-validade-expirada fraco-falhas-importantes aceitavel-so-avisos bom-tudo-certo; do
  enviar cm-braga demo-cm-braga "$DIR/kml/$caso.kml" | head -1
done
nota "Dados reais da CIM do Cávado (os dois lotes), para todos os datasets terem selo"
enviar cim-cavado demo-cim-cavado "$DIR/reais/cim-cavado-lote1.zip" cim-cavado-lote1 | head -1
enviar cim-cavado demo-cim-cavado "$DIR/reais/cim-cavado-lote2.zip" cim-cavado-lote2 | head -1
nota "Dados reais do portal MAP (exemplos/reais): Guimabus (GTFS), Contadores de Guimarães (CSV), Ciclovias de Famalicão (GeoJSON), Rede da CIM do Ave, Rede TUBA de Barcelos e Rede TUB de Braga (GTFS), suportes de bicicletas de Braga (GeoJSON)"
enviar cm-guimaraes demo-cm-guimaraes "$DIR/reais/guimaraes-guimabus.zip" guimaraes-guimabus | head -1
enviar cm-guimaraes demo-cm-guimaraes "$DIR/reais/guimaraes-contadores.csv" guimaraes-contadores | head -1
enviar cm-famalicao demo-cm-famalicao "$DIR/reais/famalicao-ciclovias.geojson" famalicao-ciclovias | head -1
enviar cim-ave demo-cim-ave "$DIR/reais/cim-ave-rede-tp.zip" cim-ave-rede-tp | head -1
enviar cm-barcelos demo-cm-barcelos "$DIR/reais/barcelos-rede-tp.zip" barcelos-rede-tp | head -1
enviar cm-braga demo-cm-braga "$DIR/reais/braga-tub.zip" braga-rede-tp | head -1
enviar cm-braga demo-cm-braga "$DIR/reais/braga-estacionamento-bicicletas.geojson" braga-estacionamento | head -1
sleep 6
psql_mapq "SELECT e.nome_ficheiro, e.dataset, CASE WHEN c.bloqueante THEN 'REJEITADO' ELSE c.selo END AS selo, c.pontuacao FROM envios e LEFT JOIN classificacoes c ON c.envio_id = e.id WHERE e.formato <> 'GTFS' OR e.nome_ficheiro LIKE 'guimaraes-%' OR e.nome_ficheiro LIKE 'famalicao-%' OR e.nome_ficheiro LIKE 'cim-ave-%' OR e.nome_ficheiro LIKE 'cim-cavado-%' OR e.nome_ficheiro LIKE 'barcelos-%' OR e.nome_ficheiro LIKE 'braga-%' ORDER BY e.recebido_em"
psql_mapq "SELECT dataset, fonte, formato, selo, pontuacao FROM catalogo ORDER BY fonte, dataset"

titulo "UC4.3, UC6.2, UC7.2 Evolução de um dataset: os envios da Rede de Braga, por ordem"
if command -v jq >/dev/null; then
  curl -s "$API/api/datasets/braga-rede-tp/historico" | jq -r '.envios[] | "  \(.recebidoEm[11:19])  \(.ficheiro)  \(if .rejeitado then "rejeitado" else "\(.selo // .estado) \(.pontuacao // "")" end)  regras \(.versaoRegras // "-")"'
else
  curl -s "$API/api/datasets/braga-rede-tp/historico" \
    | grep -o '"ficheiro":"[^"]*","estado":"[^"]*","recebidoEm":"[^"]*","rejeitado":[a-z]*,"pontuacao":[0-9a-z]*,"media":[0-9a-z]*,"selo":[^,]*,"versaoRegras":[^,]*' \
    | sed -E 's/"ficheiro":"([^"]*)","estado":"([^"]*)","recebidoEm":"[^T]*T([0-9:]{8})[^"]*","rejeitado":([a-z]*),"pontuacao":([0-9a-z]*),"media":[0-9a-z]*,"selo":"?([^",]*)"?,"versaoRegras":"?([^",]*)"?/  \3  \1  \6 \5  (\2, regras \7)/' \
    | sed -E 's/  null [0-9a-z]*  \(/  rejeitado  (/'
fi
nota "No painel: clicar na Rede de Braga, nos Selos atuais"

titulo "UC4.2, UC9.1 Indicadores por autoridade: classificação pela pontuação média dos datasets"
if command -v jq >/dev/null; then
  curl -s "$API/api/autoridades?dias=30" | jq -r '.autoridades[] | "  \(.pontuacaoMedia // "-")  \(.nome)  (\(.datasets | length) datasets, \(.envios) envios, \(.percentagemSemFalhas // "-") % sem falhas, \(.rejeitados) rejeitados)"'
else
  R=$(curl -s "$API/api/autoridades?dias=30")
  paste -d' ' \
    <(printf '%s' "$R" | grep -o '"pontuacaoMedia":[0-9a-z]*,"evolucao"' | sed -E 's/"pontuacaoMedia":([0-9a-z]*),.*/  \1/') \
    <(printf '%s' "$R" | grep -o '"nome":"[^"]*","datasets":\[' | sed -E 's/"nome":"([^"]*)".*/ \1/') \
    <(printf '%s' "$R" | grep -o '"envios":[0-9]*,"semFalhas":[0-9]*,"percentagemSemFalhas":[0-9a-z]*,"rejeitados":[0-9]*' \
      | sed -E 's/"envios":([0-9]*),"semFalhas":[0-9]*,"percentagemSemFalhas":([0-9a-z]*),"rejeitados":([0-9]*)/ (\1 envios, \2 % sem falhas, \3 rejeitados)/')
fi
nota "No painel: separador Autoridades (http://localhost:8081/autoridades)"

titulo "UC8.1 Relatório de qualidade da Câmara Municipal de Braga (últimos 30 dias)"
R=$(curl -s "$API/api/autoridades/cm-braga/relatorio?dias=30")
printf '%s' "$R" | grep -o '"numero":[0-9]*' | sed -E 's/"numero":/  relatório n.º /'
printf '%s' "$R" | grep -o '"resumo":{[^}]*}' | sed -E 's/"resumo":\{//; s/\}$//; s/,/\n/g; s/"//g; s/:/: /g' \
  | grep -E '^(envios|rejeitados|pontuacaoMedia|tentativasRecusadas|alertas|porCorrigir):' | sed 's/^/  /'
nota "No painel: Autoridades, botão Relatório (http://localhost:8081/relatorio?fonte=cm-braga&dias=30), Guardar em PDF"

titulo "O que chegou ao Portal MAP (simulado): versões e metadados (selo, pontuação, NAP)"
if command -v jq >/dev/null; then curl -s "$CKAN/simulador/publicados" | jq '.datasets'; else
  curl -s "$CKAN/simulador/publicados" | grep -o '"dataset":"[^"]*","pedido":{"extras":\[[^]]*\]' ; fi

titulo "Alertas (UC5.1), por resolver ou resolvidos (UC7.3), e avisos enviados aos publicadores (UC5.2)"
psql_mapq "SELECT id, dataset, tipo, gravidade, ocorrencias, estado, left(resolvido_por, 8) AS resolvido_por, left(motivo, 50) AS motivo FROM alertas ORDER BY id"
psql_mapq "SELECT a.tipo, v.canal, v.destinatario, left(v.texto, 70) AS texto FROM avisos v JOIN alertas a ON a.id = v.alerta_id ORDER BY v.id"

titulo "UC11.3 Regras de qualidade: o que o ecrã de configuração pede ao servidor (versão ativa, simulação, guardar)"
nota "A pontuação fica na faixa do selo (Bom 90-100, Aceitável 70-89, Fraco 40-69, Desatualizado 20-39). Ecrã: $API/regras"
if command -v jq >/dev/null; then curl -s "$API/api/regras" | jq '.ativa'; else curl -s "$API/api/regras" | head -c 600; echo; fi
nota "Se a conformidade passasse a valer 30 % (as outras 14 %): pontuação atual -> nova, por dataset"
SIM='{"pesos":{"completude":14,"valores":14,"atualidade":14,"consistencia":14,"conformidade":30,"regularidade":14}}'
if command -v jq >/dev/null; then
  curl -s -X POST "$API/api/regras/simular" -H "Content-Type: application/json" -d "$SIM" \
    | jq -r '.datasets[] | "  \(.dataset): \(.selo) \(.pontuacao) -> \(.novaPontuacao)"'
else
  curl -s -X POST "$API/api/regras/simular" -H "Content-Type: application/json" -d "$SIM"; echo
fi
nota "Sem a chave do Gestor do Pentágono, não se pode guardar (401):"
curl -s -o /dev/null -w '  HTTP %{http_code}\n' -X POST "$API/api/regras" -H "Content-Type: application/json" -d "$SIM"

titulo "UC11.4 Ativar ou desativar regra: as regras de validação, com cadeado nas obrigatórias"
if command -v jq >/dev/null; then
  curl -s "$API/api/regras" | jq -r '"  \(.catalogo | length) regras, \([.catalogo[] | select(.obrigatoria)] | length) obrigatórias (não se podem desligar)"'
fi
nota "Se a S04 (hora inválida, CSV) fosse desligada: selo e pontuação por dataset"
SIM4='{"regrasDesligadas":["S04"]}'
if command -v jq >/dev/null; then
  curl -s -X POST "$API/api/regras/simular" -H "Content-Type: application/json" -d "$SIM4" \
    | jq -r '.datasets[] | select(.novoSelo != .selo or .novaPontuacao != .pontuacao) | "  \(.dataset): \(.selo) \(.pontuacao) -> \(.novoSelo) \(.novaPontuacao)"'
else
  curl -s -X POST "$API/api/regras/simular" -H "Content-Type: application/json" -d "$SIM4"; echo
fi
nota "Uma regra exigida pelo standard (C02, ficheiro obrigatório em falta) não se pode desligar (UC11.4, fluxo 2a: 422):"
curl -s -w '\n  HTTP %{http_code}\n' -X POST "$API/api/regras" -H "Content-Type: application/json" -H "X-Chave-Gestor: demo-gestor" \
  -d '{"regrasDesligadas":["C02"],"descricao":"teste do fluxo 2a"}'
