#!/usr/bin/env bash
# Demonstração do C1 no MAP-Q (M3). Requer: o sistema a correr (docker compose up --build), curl e, de
# preferência, jq. Cada passo corresponde a um diagrama de sequência do M2.
set -euo pipefail

API=${API:-http://localhost:8081}
CKAN=${CKAN:-http://localhost:8090}
DIR="$(cd "$(dirname "$0")" && pwd)/exemplos"
JQ=$(command -v jq || echo cat)

titulo() { printf '\n\033[1;32m== %s\033[0m\n' "$1"; }

# envia um ficheiro como a fonte indicada; mostra a resposta e o tempo até ela (RNF17: menos de 2 s)
enviar() {
  local fonte=$1 chave=$2 ficheiro=$3
  curl -s -w '\n(resposta em %{time_total} s, HTTP %{http_code})\n' -X POST "$API/api/envios" \
    -H "X-Fonte: $fonte" -H "X-Chave: $chave" -H "X-Nome-Ficheiro: $(basename "$ficheiro")" -H "Content-Type: application/octet-stream" \
    --data-binary @"$ficheiro"
}

id_de() { sed -n 's/.*"id":"\([^"]*\)".*/\1/p' | head -1; }

estado() { curl -s "$API/api/envios/$1" | $JQ; }

esperar() { sleep "${1:-4}"; }

titulo "S1/S2 — GTFS válido: 202 Aceite logo, validação e publicação depois"
R=$(enviar tub demo-tub "$DIR/gtfs-valido.zip"); echo "$R"; ID1=$(echo "$R" | id_de)
esperar; estado "$ID1"

titulo "RN05 — GTFS sem stops.txt: falha bloqueante, rejeitado e publicador avisado"
R=$(enviar tub demo-tub "$DIR/gtfs-sem-paragens.zip"); echo "$R"; ID2=$(echo "$R" | id_de)
esperar; estado "$ID2"

titulo "RN06 — calendário expirado: publicado com selo Desatualizado e aviso"
R=$(enviar avic demo-avic "$DIR/gtfs-expirado.zip"); echo "$R"; ID3=$(echo "$R" | id_de)
esperar; estado "$ID3"

titulo "S3 — o Portal MAP cai"
curl -s -X POST "$CKAN/simulador/disponivel?valor=false"; echo
R=$(enviar tub demo-tub "$DIR/gtfs-com-falhas.zip"); echo "$R"; ID4=$(echo "$R" | id_de)
R=$(enviar avic demo-avic "$DIR/gtfs-valido.zip"); echo "$R"; ID5=$(echo "$R" | id_de)
esperar 6
echo "Os dois envios foram validados e classificados; o primeiro aguarda o portal e o segundo está na fila do tópico:"
curl -s "$API/api/envios/$ID4" | sed -n 's/.*"estado":"\([^"]*\)".*/  envio 4: \1/p' | head -1
curl -s "$API/api/envios/$ID5" | sed -n 's/.*"estado":"\([^"]*\)".*/  envio 5: \1/p' | head -1

titulo "S3 — o Portal MAP volta: as publicações pendentes seguem sozinhas"
curl -s -X POST "$CKAN/simulador/disponivel?valor=true"; echo
echo "(a próxima tentativa pode demorar até 30 s, por causa da espera crescente da DC7)"
for i in $(seq 1 20); do
  E4=$(curl -s "$API/api/envios/$ID4" | sed -n 's/.*"estado":"\([^"]*\)".*/\1/p' | head -1)
  E5=$(curl -s "$API/api/envios/$ID5" | sed -n 's/.*"estado":"\([^"]*\)".*/\1/p' | head -1)
  echo "  envio 4: $E4 · envio 5: $E5"
  [[ "$E4" == "publicado" && "$E5" == "publicado" ]] && break
  sleep 5
done

titulo "Fonte não registada: recusada (RFT03)"
enviar intrusa errada "$DIR/gtfs-valido.zip"

titulo "Outros formatos: rota própria de cada formato (DC3)"
curl -s -X POST "$API/api/envios" -H "X-Fonte: cmb" -H "X-Chave: demo-cmb" -H "X-Nome-Ficheiro: paragens.geojson" -H "Content-Type: application/octet-stream" \
  --data-binary @"$DIR/paragens.geojson"; echo

titulo "O que chegou ao Portal MAP (simulado)"
curl -s "$CKAN/simulador/publicados" | $JQ

titulo "Avisos enviados aos publicadores (tabela avisos)"
docker compose exec -T postgres psql -U mapq -d mapq -c \
  "SELECT a.tipo, v.canal, v.destinatario, left(v.texto, 90) AS texto FROM avisos v JOIN alertas a ON a.id = v.alerta_id ORDER BY v.id" \
  2>/dev/null || echo "(corra dentro da pasta do docker-compose.yml para ver a tabela)"
