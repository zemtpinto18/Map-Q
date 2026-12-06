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
  local fonte=$1 chave=$2 ficheiro=$3
  curl -s -w '\n(resposta em %{time_total} s, HTTP %{http_code})\n' -X POST "$API/api/envios" \
    -H "X-Fonte: $fonte" -H "X-Chave: $chave" -H "X-Nome-Ficheiro: $(basename "$ficheiro")" \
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
R=$(enviar tub demo-tub "$DIR/gtfs-valido.zip"); echo "$R"; ID1=$(echo "$R" | id_de)
esperar; resumo "$ID1"

titulo "RN05 — GTFS sem stops.txt: falha Bloqueante, rejeitado e publicador avisado"
R=$(enviar tub demo-tub "$DIR/gtfs-sem-paragens.zip"); echo "$R"; ID2=$(echo "$R" | id_de)
esperar; resumo "$ID2"

titulo "UC5.1 2a — o mesmo problema outra vez: junta-se ao alerta aberto, sem novo email"
R=$(enviar tub demo-tub "$DIR/gtfs-sem-paragens.zip"); ID2b=$(echo "$R" | id_de)
esperar; resumo "$ID2b"

titulo "RN04 — GTFS com falhas Importantes: publicado com selo Fraco, sem NAP, publicador avisado (RN06)"
R=$(enviar tub demo-tub "$DIR/gtfs-com-falhas.zip"); echo "$R"; ID3=$(echo "$R" | id_de)
esperar; resumo "$ID3"

titulo "RN01 — calendário expirado: publicado com selo Desatualizado e aviso (RN06)"
R=$(enviar avic demo-avic "$DIR/gtfs-expirado.zip"); echo "$R"; ID4=$(echo "$R" | id_de)
esperar; resumo "$ID4"

titulo "RN07 — dataset sem licença nos metadados: falha Importante de conformidade, selo Fraco"
R=$(enviar cmg demo-cmg "$DIR/gtfs-valido.zip"); echo "$R"; ID5=$(echo "$R" | id_de)
esperar; resumo "$ID5"

titulo "S3 — o Portal MAP cai: o envio fica \"a aguardar publicação\"; a validação continua (RNF19)"
curl -s -X POST "$CKAN/simulador/disponivel?valor=false"; echo
R=$(enviar tub demo-tub "$DIR/gtfs-valido.zip"); ID6=$(echo "$R" | id_de)
R=$(enviar avic demo-avic "$DIR/gtfs-valido.zip"); ID7=$(echo "$R" | id_de)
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
R=$(enviar tub demo-tub "$DIR/gtfs-valido.zip"); ID8=$(echo "$R" | id_de)
esperar 8
echo "envio 8: $(estado_de "$ID8")"
curl -s -X POST "$CKAN/simulador/metadados?valor=true"; echo
esperar_estado "$ID8" "publicado" 12

titulo "RNF19, DC6 — uma mensagem estragada no tópico envios vai para os rejeitados e não para o pipeline"
printf 'tub-gtfs:isto nao e json\n' | MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server kafka-1:9092 --topic envios --property parse.key=true --property key.separator=: \
  || nota "(corra na pasta do docker-compose.yml para escrever no Kafka)"
R=$(enviar tub demo-tub "$DIR/gtfs-valido.zip"); ID9=$(echo "$R" | id_de)
nota "O envio seguinte, na mesma partição (dataset tub-gtfs), é validado e publicado normalmente:"
esperar_estado "$ID9" "publicado" 8
echo "No tópico rejeitados, com o motivo (guardado 30 dias):"
MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka-1:9092 \
  --topic rejeitados --from-beginning --timeout-ms 5000 2>/dev/null | tail -3 || true

titulo "RFT03 — tentativas recusadas ficam registadas (fonte desconhecida, formato não suportado)"
enviar intrusa errada "$DIR/gtfs-valido.zip"
printf 'isto não é um formato aceite' > "${TMPDIR:-/tmp}/mapq-texto.bin"
enviar tub demo-tub "${TMPDIR:-/tmp}/mapq-texto.bin"
psql_mapq "SELECT fonte, nome_ficheiro, codigo_http, motivo FROM tentativas_recusadas ORDER BY id"

titulo "Outros formatos: rota própria de cada formato (DC3)"
enviar cmb demo-cmb "$DIR/paragens.geojson"
enviar cmb demo-cmb "$DIR/ocupacao.csv"

titulo "O que chegou ao Portal MAP (simulado): versões e metadados (selo, pontuação, NAP)"
if command -v jq >/dev/null; then curl -s "$CKAN/simulador/publicados" | jq '.datasets'; else
  curl -s "$CKAN/simulador/publicados" | grep -o '"dataset":"[^"]*","pedido":{"extras":\[[^]]*\]' ; fi

titulo "Alertas (UC5.1) e avisos enviados aos publicadores (UC5.2)"
psql_mapq "SELECT id, dataset, tipo, gravidade, ocorrencias, left(motivo, 60) AS motivo FROM alertas ORDER BY id"
psql_mapq "SELECT a.tipo, v.canal, v.destinatario, left(v.texto, 70) AS texto FROM avisos v JOIN alertas a ON a.id = v.alerta_id ORDER BY v.id"
