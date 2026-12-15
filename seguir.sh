#!/usr/bin/env bash
# Segue um envio do princípio ao fim nos logs de todos os nós, pelo identificador (guião do M3: logs rastreáveis).
# Uso: ./seguir.sh <id do envio>   (o id, ou só o início dele, vem na resposta 202 e no relatório do envio no painel)
# Cada linha: hora, tempo desde o primeiro registo, nó (réplica) e o que o filter fez com o envio.
# Ficam de fora os pedidos HTTP do balanceador (consultas ao estado do envio), que não são passos do pipeline.
set -euo pipefail
[ $# -eq 1 ] || { echo "Uso: $0 <id do envio>"; exit 1; }

cd "$(dirname "$0")"
# com o teste de recombinação a correr, a F8 (serviço auditoria) só existe no docker-compose.recombinar.yml
ficheiros=(-f docker-compose.yml)
[ -f docker-compose.recombinar.yml ] && ficheiros+=(-f docker-compose.recombinar.yml)
linhas=$(docker compose "${ficheiros[@]}" logs --no-color --timestamps 2>/dev/null | grep -F "$1" | grep -v '^balanceador' || true)
[ -n "$linhas" ] || { echo "Nenhum registo com \"$1\" nos logs (os logs perdem-se quando um contentor é recriado)."; exit 1; }

printf '%s\n' "$linhas" | awk -F' [|] ' '{
  split($2, t, " "); resto = substr($2, length(t[1]) + 2)
  sub(/^[0-9:.]+ (INFO|WARN|ERROR) /, "", resto)            # a hora e o nível já estão na linha
  sub(/^Rotas[A-Za-z]+ - /, "", resto)                       # o nome do filter já vem na mensagem (F6, F7, F8)
  split(substr(t[1], 12, 15), h, ":"); s = h[1] * 3600 + h[2] * 60 + h[3]
  gsub(/ +$/, "", $1); printf "%.3f\t%s\t%s\t%s\n", s, substr(t[1], 12, 12), $1, resto
}' | sort -n | awk -F'\t' '
  NR == 1 { t0 = $1; printf "%-12s  %-8s  %-14s  %s\n", "hora", "+tempo", "contentor", "o que aconteceu" }
  { printf "%-12s  %6.2f s  %-14s  %s\n", $2, $1 - t0, $3, $4 }'
