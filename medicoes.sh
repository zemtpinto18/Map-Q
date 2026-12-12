#!/usr/bin/env bash
# Medições para a secção 8 do relatório do M3, a correr depois do demo.sh (e, se quiser, do carga.sh):
#   RNF07  tempo de validação de cada ficheiro, do maior para o menor (inclui os ficheiros reais do portal MAP)
#   RNF08  tempo entre a receção de um envio e o aviso ao publicador
#   RNF05  estado final de todos os envios (nenhum deve ficar parado a meio)
#   DC6    mensagens postas de parte no tópico rejeitados
# Uso: ./medicoes.sh
set -euo pipefail
cd "$(dirname "$0")"
psql_mapq() { MSYS_NO_PATHCONV=1 docker compose exec -T postgres psql -U mapq -d mapq -c "$1"; }

echo "== RNF07: tempo de validação e classificação por ficheiro (os 15 maiores; exclui os envios do carga.sh)"
psql_mapq "
SELECT e.nome_ficheiro AS ficheiro, e.formato, round(e.tamanho / 1048576.0, 2) AS mb,
       round(EXTRACT(EPOCH FROM (v.validado_em - e.recebido_em))::numeric, 2) AS validado_s,
       round(EXTRACT(EPOCH FROM (c.em - e.recebido_em))::numeric, 2) AS classificado_s,
       e.estado
FROM envios e
JOIN validacoes v ON v.envio_id = e.id
LEFT JOIN LATERAL (SELECT min(em) em FROM transicoes t WHERE t.envio_id = e.id
                   AND t.para IN ('PRONTO_A_PUBLICAR','REJEITADO')) c ON TRUE
WHERE e.nome_ficheiro NOT LIKE 'carga-%'
ORDER BY e.tamanho DESC NULLS LAST LIMIT 15;"

echo "== RNF08: da receção do envio ao aviso ao publicador (todos os avisos)"
psql_mapq "
SELECT count(*) AS avisos,
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY s)::numeric, 2) AS p50_s,
       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY s)::numeric, 2) AS p95_s,
       round(max(s)::numeric, 2) AS max_s
FROM (SELECT EXTRACT(EPOCH FROM (a.enviado_em - e.recebido_em)) s
      FROM avisos a JOIN alertas al ON al.id = a.alerta_id JOIN envios e ON e.id = al.envio_id) x;"

echo "== RNF05: estado de todos os envios"
psql_mapq "SELECT estado, count(*) FROM envios GROUP BY estado ORDER BY estado;"

echo "== RFT03: tentativas recusadas à entrada, por motivo"
psql_mapq "SELECT codigo_http, motivo, count(*) FROM tentativas_recusadas GROUP BY codigo_http, motivo ORDER BY codigo_http;"

echo "== DC6: mensagens no tópico rejeitados"
MSYS_NO_PATHCONV=1 docker compose exec -T kafka-1 /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server kafka-1:9092 \
  --topic rejeitados 2>/dev/null | awk -F: '{s += $3} END {print "  " s " mensagens"}' || true
