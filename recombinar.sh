#!/usr/bin/env bash
# Teste de recombinação do pipeline (guião do M3, secção 7; Pipes and Filters, propriedade 5).
#   Condição inicial: o MAP-Q a correr (docker compose up -d) com o pipeline do M2.
#   Passos: 1) insere o filter F8 Auditar entre a F4 e a F5, só com configuração (docker-compose.recombinar.yml);
#           2) envia um GTFS e verifica que passou pela F8 (log de auditoria) e foi publicado pela F5;
#           3) retira a F8 e verifica que o pipeline original continua a publicar.
#   O que se mede: o estado final de cada envio e as linhas de auditoria. A prova de que nenhum outro filter foi
#   alterado é o diff do commit que acrescentou a F8 (git show --stat), que só tem ficheiros novos.
set -euo pipefail

API=${API:-http://localhost:8081}
DIR="$(cd "$(dirname "$0")" && pwd)/exemplos"

enviar() {
  curl -s -X POST "$API/api/envios" -H "X-Fonte: cm-braga" -H "X-Chave: demo-cm-braga" -H "X-Dataset: braga-rede-tp" \
    -H "X-Nome-Ficheiro: recombinar-$1.zip" -H "Content-Type: application/octet-stream" \
    --data-binary @"$DIR/gtfs/bom-tudo-certo.zip" | sed -n 's/.*"id":"\([^"]*\)".*/\1/p'
}

esperar_publicado() {
  for _ in $(seq 1 60); do
    estado=$(curl -s "$API/api/envios/$1" | sed -n 's/.*"estado":"\([^"]*\)".*/\1/p' | head -1)
    case "$estado" in publicado|rejeitado) echo "$estado"; return;; esac
    sleep 1
  done
  echo "$estado (ainda não terminou)"
}

echo "== 1. Inserir a F8 Auditar entre a F4 e a F5 (só configuração)"
docker compose -f docker-compose.yml -f docker-compose.recombinar.yml up -d --build validacao auditoria
sleep 25
docker compose -f docker-compose.yml -f docker-compose.recombinar.yml ps validacao auditoria

echo
echo "== 2. Um envio atravessa o pipeline com a F8"
ID=$(enviar com-f8)
echo "envio $ID: $(esperar_publicado "$ID")"
echo "Linhas de auditoria da F8 para este envio:"
docker compose -f docker-compose.yml -f docker-compose.recombinar.yml logs auditoria 2>/dev/null | grep "AUDITORIA envio $ID" || echo "  (nenhuma)"

echo
echo "== 3. Retirar a F8: a F4 volta a escrever em prontos-a-publicar"
docker compose up -d --remove-orphans validacao
sleep 25
ID2=$(enviar sem-f8)
echo "envio $ID2: $(esperar_publicado "$ID2")"

echo
echo "== Ficheiros alterados pelo commit que acrescentou a F8 (devem ser só ficheiros novos):"
git log --oneline -1 -- src/main/java/pt/uminho/mapq/auditoria 2>/dev/null || true
C=$(git log --format=%h -1 -- src/main/java/pt/uminho/mapq/auditoria 2>/dev/null || true)
[ -n "$C" ] && git show --stat --format= "$C" || echo "  (faça commit da F8 em separado para obter a prova)"
