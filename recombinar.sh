#!/usr/bin/env bash
# Teste de recombinação do pipeline (guião do M3: inserir ou retirar um filter sem mexer nos outros).
#   Condição inicial: o MAP-Q a correr (docker compose up -d) com o pipeline do M2.
#   Passos: 1) insere o filter F8 Auditar entre a F4 e a F5, só com configuração (docker-compose.recombinar.yml);
#           2) envia um GTFS e mostra o caminho dele nos logs: F4 -> F8 -> F5;
#           3) retira a F8 e mostra que o pipeline original continua a publicar: F4 -> F5;
#           4) mostra o commit que acrescentou a F8, que só tem ficheiros novos.
#   O resultado fica também em recombinar.txt (sem cores) e o texto do Docker em recombinar-docker.log.
set -euo pipefail
cd "$(dirname "$0")"

API=${API:-http://localhost:8081}
COM_F8=(-f docker-compose.yml -f docker-compose.recombinar.yml)
exec > >(tee >(sed 's/\x1b\[[0-9;]*m//g' > recombinar.txt)) 2>&1
: > recombinar-docker.log

titulo() { printf '\n\033[1;32m== %s\033[0m\n' "$1"; }
nota() { printf '\033[2m%s\033[0m\n' "$1"; }
ok() { printf '  \033[1;32mOK\033[0m  %s\n' "$1"; }
falhou() { printf '  \033[1;31mFALHOU\033[0m  %s\n' "$1"; FALHAS=$((FALHAS + 1)); }
FALHAS=0

# corre um comando do Docker com o texto dele no ficheiro de registo; se falhar, mostra o fim do registo
docker_calado() {
  if ! "$@" >> recombinar-docker.log 2>&1; then
    echo "  O Docker falhou. Últimas linhas de recombinar-docker.log:"; tail -15 recombinar-docker.log; exit 1
  fi
}

enviar() {
  curl -s -X POST "$API/api/envios" -H "X-Fonte: cm-braga" -H "X-Chave: demo-cm-braga" -H "X-Dataset: braga-rede-tp" \
    -H "X-Nome-Ficheiro: recombinar-$1.zip" -H "Content-Type: application/octet-stream" \
    --data-binary @exemplos/gtfs/bom-tudo-certo.zip | sed -n 's/.*"id":"\([^"]*\)".*/\1/p'
}

# espera que o envio chegue ao fim (no máximo 2 minutos) e escreve o estado
esperar_fim() {
  local estado=""
  for _ in $(seq 1 120); do
    estado=$(curl -s "$API/api/envios/$1" | sed -n 's/.*"estado":"\([^"]*\)".*/\1/p' | head -1)
    case "$estado" in publicado|rejeitado) break;; esac
    sleep 1
  done
  echo "$estado"
}

topico_da_f4() { docker compose "${COM_F8[@]}" exec -T validacao printenv TOPICO_F4_SAIDA 2>/dev/null | tr -d '\r' || true; }
replicas_f8() { docker compose "${COM_F8[@]}" ps -q auditoria 2>/dev/null | grep -c . || true; }

# o caminho do envio nos logs, só com os filters que interessam aqui (F4, F8 e F5)
caminho() { { ./seguir.sh "$1" 2>/dev/null || true; } | grep -E 'hora|F4-|F8 |F5-publicar - Envio' || true; }

titulo "Teste de recombinação: acrescentar e retirar um filter sem mexer no código dos outros"
nota "Pipeline normal:  F4 Classificar --[prontos-a-publicar]--> F5 Publicar"
nota "Com a F8:         F4 Classificar --[auditoria]--> F8 Auditar --[prontos-a-publicar]--> F5 Publicar"
nota "A única mudança é a configuração: o tópico onde a F4 escreve (TOPICO_F4_SAIDA) e um serviço novo."

titulo "1. Inserir a F8 (docker-compose.recombinar.yml)"
nota "(a recriar o nó de validação com a configuração nova e a arrancar a F8; pode levar 1 a 2 minutos)"
docker_calado docker compose "${COM_F8[@]}" up -d --build --quiet-pull validacao auditoria
sleep 15
echo "  tópico de saída da F4: $(topico_da_f4)"
echo "  réplicas da F8 a correr: $(replicas_f8)"

titulo "2. Um envio atravessa o pipeline com a F8"
ID=$(enviar com-f8)
ESTADO=$(esperar_fim "$ID")
echo "  envio $ID: $ESTADO"
caminho "$ID"
RASTO=$(./seguir.sh "$ID" 2>/dev/null || true)
if [ "$ESTADO" = publicado ] && [[ "$RASTO" == *"F8 Auditar"* ]]; then
  ok "o envio passou pela F8 e foi publicado pela F5"
else
  falhou "o envio não passou pela F8 ou não foi publicado"
fi

titulo "3. Retirar a F8: a F4 volta a escrever em prontos-a-publicar"
docker_calado docker compose up -d --remove-orphans validacao
sleep 15
T=$(topico_da_f4); echo "  tópico de saída da F4: ${T:-prontos-a-publicar (o valor por omissão)}"
echo "  réplicas da F8 a correr: $(replicas_f8)"
ID2=$(enviar sem-f8)
ESTADO2=$(esperar_fim "$ID2")
echo "  envio $ID2: $ESTADO2"
caminho "$ID2"
RASTO2=$(./seguir.sh "$ID2" 2>/dev/null || true)
if [ "$ESTADO2" = publicado ] && [[ "$RASTO2" != *"F8 Auditar"* ]]; then
  ok "sem a F8, o pipeline original continua a publicar"
else
  falhou "sem a F8, o envio não foi publicado como antes"
fi

titulo "4. O commit que acrescentou a F8 só tem ficheiros novos"
C=$(git log --diff-filter=A --format=%h -1 -- src/main/java/pt/uminho/mapq/auditoria/RotasAuditoria.java 2>/dev/null || true)
if [ -z "$C" ]; then
  falhou "não há nenhum commit com a F8 (faça commit da F8 em separado para obter esta prova)"
else
  git --no-pager show --stat=100 --format='  commit %h  %s' "$C"
  ALTERADOS=$(git --no-pager show --name-status --format= "$C" | grep -vc '^A' || true)
  if [ "$ALTERADOS" -eq 0 ]; then
    ok "nenhum ficheiro existente foi alterado ou apagado: os filters F1 a F7 ficaram iguais"
  else
    falhou "o commit altera $ALTERADOS ficheiro(s) que já existiam"
  fi
fi

titulo "Resultado"
if [ "$FALHAS" -eq 0 ]; then ok "teste de recombinação passou"; else falhou "$FALHAS verificação(ões) falharam"; fi
nota "Resultado guardado em recombinar.txt; o texto do Docker em recombinar-docker.log."
