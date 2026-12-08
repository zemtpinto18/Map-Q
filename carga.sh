#!/usr/bin/env bash
# Teste de carga simples para o RNF17 e o RNF18: envia N ficheiros GTFS com P pedidos em paralelo e mede o
# tempo até à resposta "202 Aceite". Uso: ./carga.sh [N=100] [P=10]
# Para ver a elasticidade, repita com mais réplicas do nó de validação:
#   docker compose up -d --scale validacao=4   (até 10, uma por cada partição usada; M2: 2 a 10 réplicas)
set -euo pipefail

N=${1:-100}
P=${2:-10}
API=${API:-http://localhost:8081}
FICHEIRO="$(cd "$(dirname "$0")" && pwd)/exemplos/gtfs/bom-tudo-certo.zip"
SAIDA=$(mktemp)

echo "A enviar $N envios, $P de cada vez..."
INICIO=$(date +%s)
seq "$N" | xargs -P "$P" -I{} curl -s -o /dev/null -w '%{http_code} %{time_total}\n' -X POST "$API/api/envios" \
  -H "X-Fonte: cm-braga" -H "X-Chave: demo-cm-braga" -H "X-Nome-Ficheiro: carga-{}.zip" -H "Content-Type: application/octet-stream" --data-binary @"$FICHEIRO" >> "$SAIDA"
FIM=$(date +%s)

echo "Respostas por código HTTP:"
cut -d' ' -f1 "$SAIDA" | sort | uniq -c
echo "Tempo até à resposta (s): percentil 50, 95 e máximo"
cut -d' ' -f2 "$SAIDA" | sort -n | awk '{a[NR]=$1} END {printf "  p50=%.3f  p95=%.3f  max=%.3f\n", a[int(NR*0.5)], a[int(NR*0.95)], a[NR]}'
echo "Duração total: $((FIM - INICIO)) s"
echo
echo "Atraso de cada consumidor (mensagens por tratar em cada tópico):"
MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka-1:9092 \
  --describe --all-groups 2>/dev/null | awk 'NR==1 || /mapq/ {print "  " $1, $2, $3, $6}' || true
rm -f "$SAIDA"
