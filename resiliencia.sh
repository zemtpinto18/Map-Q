#!/usr/bin/env bash
# Teste de resiliência para o RNF04, o RNF05 e o RNF19 (M2, Tabela 29): durante uma carga, para à força uma
# réplica do nó de validação e um broker do Kafka, volta a ligá-los e verifica que nenhum envio se perdeu.
# Uso: ./resiliencia.sh [N=100] [P=10]
set -euo pipefail
cd "$(dirname "$0")"
N=${1:-100}
P=${2:-10}
SAIDA=$(mktemp)

echo "A iniciar uma carga de $N envios ($P de cada vez)..."
./carga.sh "$N" "$P" > "$SAIDA" 2>&1 &
CARGA=$!

sleep 4
REPLICA=$(docker compose ps -q validacao | head -1)
echo "$(date +%T)  falha: paragem à força de uma réplica do nó de validação (${REPLICA:0:12}) e do broker kafka-2"
docker kill "$REPLICA" >/dev/null
docker compose kill kafka-2 >/dev/null 2>&1

sleep 30
echo "$(date +%T)  recuperação: a réplica e o broker voltam a arrancar"
docker start "$REPLICA" >/dev/null
docker compose start kafka-2 >/dev/null 2>&1

echo "$(date +%T)  à espera que a carga termine..."
wait "$CARGA" || true
echo
cat "$SAIDA"
rm -f "$SAIDA"
echo
echo "Resultado esperado: todas as respostas 202, \"Envios por terminar: 0\" e os $N envios em PUBLICADO (RNF05)."
