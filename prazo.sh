#!/usr/bin/env bash
# Prazo de publicação (F5): com o Portal MAP em baixo, a F5 tenta de novo com espera crescente, mas só até ao prazo
# (PUBLICACAO_PRAZO_MS, contado desde a classificação; por omissão 1 hora). Depois cancela a publicação, guarda a
# mensagem nos rejeitados e o publicador é avisado (F6, F7). Um envio publicado mais tarde resolve o alerta.
# Para o teste demorar pouco, o nó de publicação é recriado com um prazo de 1 minuto e, no fim, volta à 1 hora.
# Uso: ./prazo.sh   (com o sistema a correr: docker compose up -d)
set -euo pipefail
cd "$(dirname "$0")"

API=${API:-http://localhost:8081}
CKAN=${CKAN:-http://localhost:8090}
DIR="$(pwd)/exemplos"
PRAZO_MS=${PRAZO_MS:-60000}

titulo() { printf '\n\033[1;32m== %s\033[0m\n' "$1"; }
nota() { printf '\033[2m%s\033[0m\n' "$1"; }
enviar() {
  curl -s -X POST "$API/api/envios" -H "X-Fonte: cm-braga" -H "X-Chave: demo-cm-braga" \
    -H "X-Nome-Ficheiro: $(basename "$1")" -H "Content-Type: application/octet-stream" --data-binary @"$1"
}
id_de() { sed -n 's/.*"id":"\([^"]*\)".*/\1/p' | head -1; }
estado_de() { curl -s "$API/api/envios/$1" | sed -n 's/.*"estado":"\([^"]*\)".*/\1/p' | head -1; }
esperar_estado() {
  local id=$1 alvo=$2 n=${3:-12} e=""
  for _ in $(seq 1 "$n"); do
    e=$(estado_de "$id")
    printf '  %s  %s\n' "$(date +%T)" "$e"
    [[ "$e" == "$alvo" ]] && return 0
    sleep 5
  done
  return 1
}
psql_mapq() { MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U mapq -d mapq -c "$1"; }
repor() {
  curl -s -o /dev/null -X POST "$CKAN/simulador/disponivel?valor=true" || true
  docker compose up -d publicacao >/dev/null 2>&1 || true
}
trap repor EXIT

titulo "Preparação: nó de publicação com um prazo de $((PRAZO_MS / 1000)) s (em vez de 1 hora)"
PUBLICACAO_PRAZO_MS=$PRAZO_MS docker compose up -d publicacao
sleep 20

titulo "1. O Portal MAP cai e chega um envio: fica \"a aguardar publicação\" e a F5 volta a tentar"
curl -s -X POST "$CKAN/simulador/disponivel?valor=false"; echo
ID1=$(enviar "$DIR/gtfs/bom-tudo-certo.zip" | id_de)
echo "envio $ID1"
esperar_estado "$ID1" "a aguardar publicação" 6 || true

titulo "2. Passa o prazo sem o portal voltar: a publicação é cancelada"
nota "(as tentativas são aos 2, 4, 8, 16 e depois de 30 em 30 s; o cancelamento chega pouco depois do prazo)"
esperar_estado "$ID1" "publicação cancelada" 30

titulo "3. O publicador foi avisado (alerta aberto pela F6 e aviso da F7)"
psql_mapq "SELECT a.id, a.tipo, a.estado, left(w.texto, 110) AS aviso FROM alertas a LEFT JOIN avisos w ON w.alerta_id = a.id AND w.canal = 'email' WHERE a.envio_id = '$ID1';"

titulo "4. A mensagem ficou no tópico rejeitados, com o motivo"
MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server kafka-1:9092 \
  --topic rejeitados --from-beginning --timeout-ms 5000 2>/dev/null | grep "$ID1" | cut -c1-220 || true

titulo "5. O portal volta e o publicador reenvia: o envio é publicado e o alerta fica resolvido"
curl -s -X POST "$CKAN/simulador/disponivel?valor=true"; echo
ID2=$(enviar "$DIR/gtfs/bom-tudo-certo.zip" | id_de)
echo "envio $ID2"
esperar_estado "$ID2" "publicado" 12
sleep 3
psql_mapq "SELECT id, tipo, estado, resolvido_por FROM alertas WHERE envio_id = '$ID1';"

titulo "Fim: o nó de publicação volta ao prazo de 1 hora"
echo
echo "Resultado esperado: envio 1 em \"publicação cancelada\", com um alerta PUBLICACAO_CANCELADA, um aviso ao publicador"
echo "e a mensagem nos rejeitados; envio 2 \"publicado\" e o alerta do envio 1 \"resolvido\" pelo envio 2."
