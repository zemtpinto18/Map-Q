#!/usr/bin/env bash
# Teste de carga para o RNF17 e o RNF18 (M2, Tabela 5).
#   1. Envia N ficheiros, P de cada vez, repartidos pelos 10 datasets do catálogo (como num fim de mês, em que
#      várias autoridades enviam ao mesmo tempo), e mede o tempo até à resposta "202 Aceite" (RNF17).
#   2. Espera que todos os envios terminem o pipeline (publicado ou rejeitado) e mede o tempo de processamento
#      de cada envio e o débito do sistema (RNF07, RNF18).
# Uso: ./carga.sh [N=100] [P=10]
# Para ver a elasticidade, repita com mais réplicas do nó de validação:
#   docker compose up -d --scale validacao=4   (até 10; M2: 2 a 10 réplicas)
# Nota: a chave das mensagens é o dataset (ordem dos envios de cada dataset, secção 5.5 do relatório), por isso
# os envios de um mesmo dataset são tratados um a um; o paralelismo vem de haver vários datasets.
set -euo pipefail

N=${1:-100}
P=${2:-10}
API=${API:-http://localhost:8081}
DIR="$(cd "$(dirname "$0")" && pwd)/exemplos"
RUN=$(date +%s)
SAIDA=$(mktemp)

# fonte|dataset|ficheiro (os ficheiros "bom-tudo-certo" de cada formato)
DESTINOS=(
  "cm-braga|braga-rede-tp|gtfs/bom-tudo-certo.zip"
  "cm-braga|braga-carregamento|kml/bom-tudo-certo.kml"
  "cm-braga|braga-estacionamento|geojson/bom-tudo-certo.geojson"
  "cm-guimaraes|guimaraes-guimabus|gtfs/bom-tudo-certo.zip"
  "cm-guimaraes|guimaraes-contadores|csv/bom-tudo-certo.csv"
  "cm-barcelos|barcelos-rede-tp|gtfs/bom-tudo-certo.zip"
  "cm-famalicao|famalicao-ciclovias|geojson/bom-tudo-certo.geojson"
  "cim-ave|cim-ave-rede-tp|gtfs/bom-tudo-certo.zip"
  "cim-cavado|cim-cavado-lote1|gtfs/bom-tudo-certo.zip"
  "cim-cavado|cim-cavado-lote2|gtfs/bom-tudo-certo.zip"
)

enviar_um() {
  local i=$1 d=${DESTINOS[$(( ($1 - 1) % ${#DESTINOS[@]} ))]}
  local fonte=${d%%|*} resto=${d#*|}; local dataset=${resto%%|*} ficheiro=${resto#*|}
  local ext=${ficheiro##*.}
  curl -s -o /dev/null -w '%{http_code} %{time_total}\n' -X POST "$API/api/envios" \
    -H "X-Fonte: $fonte" -H "X-Chave: demo-$fonte" -H "X-Dataset: $dataset" \
    -H "X-Nome-Ficheiro: carga-$RUN-$i.$ext" -H "Content-Type: application/octet-stream" \
    --data-binary @"$DIR/$ficheiro"
}
export -f enviar_um; export API DIR RUN
export DESTINOS_TXT="$(printf '%s\n' "${DESTINOS[@]}")"

psql_mapq() { MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U mapq -d mapq -At -F ' ' -c "$1"; }

echo "Réplicas do nó de validação: $(docker compose ps -q validacao 2>/dev/null | wc -l | tr -d ' ')"
echo "A enviar $N envios, $P de cada vez, por ${#DESTINOS[@]} datasets..."
INICIO=$(date +%s)
seq "$N" | xargs -P "$P" -I{} bash -c 'mapfile -t DESTINOS <<< "$DESTINOS_TXT"; enviar_um {}' >> "$SAIDA"
FIM=$(date +%s)

echo
echo "== RNF17: confirmação da receção"
echo "Respostas por código HTTP:"
cut -d' ' -f1 "$SAIDA" | sort | uniq -c
echo "Tempo até à resposta (s): percentil 50, 95 e máximo"
cut -d' ' -f2 "$SAIDA" | sort -n | awk '{a[NR]=$1} END {printf "  p50=%.3f  p95=%.3f  max=%.3f\n", a[int(NR*0.5)], a[int(NR*0.95)], a[NR]}'
echo "Duração dos envios: $((FIM - INICIO)) s"
rm -f "$SAIDA"

echo
echo "== Processamento: à espera que todos os envios terminem o pipeline (máximo 20 minutos)..."
FILTRO="nome_ficheiro LIKE 'carga-$RUN-%'"
for _ in $(seq 600); do
  FALTAM=$(psql_mapq "SELECT count(*) FROM envios WHERE $FILTRO AND estado NOT IN ('PUBLICADO','REJEITADO')" | tr -d '\r')
  [ "$FALTAM" = "0" ] && break
  sleep 2
done
echo "Envios por terminar: $FALTAM"

echo
echo "== RNF07 e RNF18: tempo de processamento (desde a receção) e débito"
psql_mapq "
WITH e AS (SELECT id, recebido_em FROM envios WHERE $FILTRO),
     c AS (SELECT t.envio_id, EXTRACT(EPOCH FROM (t.em - e.recebido_em)) s FROM transicoes t JOIN e ON e.id = t.envio_id
           WHERE t.para IN ('PRONTO_A_PUBLICAR','REJEITADO')),
     p AS (SELECT t.envio_id, EXTRACT(EPOCH FROM (t.em - e.recebido_em)) s FROM transicoes t JOIN e ON e.id = t.envio_id
           WHERE t.para = 'PUBLICADO')
SELECT 'validado e classificado (s): p50=' || round(percentile_cont(0.5) WITHIN GROUP (ORDER BY s)::numeric, 2)
       || '  p95=' || round(percentile_cont(0.95) WITHIN GROUP (ORDER BY s)::numeric, 2)
       || '  max=' || round(max(s)::numeric, 2) FROM c
UNION ALL
SELECT 'publicado (s):              p50=' || round(percentile_cont(0.5) WITHIN GROUP (ORDER BY s)::numeric, 2)
       || '  p95=' || round(percentile_cont(0.95) WITHIN GROUP (ORDER BY s)::numeric, 2)
       || '  max=' || round(max(s)::numeric, 2) FROM p
UNION ALL
SELECT 'estados finais: ' || string_agg(estado || '=' || n, '  ') FROM
       (SELECT estado, count(*) n FROM envios WHERE $FILTRO GROUP BY estado ORDER BY estado) x
UNION ALL
SELECT 'do primeiro envio ao último publicado: ' || round(EXTRACT(EPOCH FROM (max(t.em) - min(e.recebido_em)))::numeric, 1)
       || ' s  ->  ' || round((count(DISTINCT e.id) / NULLIF(EXTRACT(EPOCH FROM (max(t.em) - min(e.recebido_em))), 0) * 60)::numeric, 1)
       || ' envios por minuto'
FROM e JOIN transicoes t ON t.envio_id = e.id;"

echo
echo "Atraso de cada consumidor (mensagens por tratar em cada tópico):"
MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka-1:9092 \
  --describe --all-groups 2>/dev/null | awk 'NR==1 || /mapq/ {print "  " $1, $2, $3, $6}' || true
