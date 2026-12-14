#!/usr/bin/env bash
# Segue um envio do princípio ao fim nos logs de todos os nós, pelo número do envio (guião do M3, secção 6, ponto 6).
# Uso: ./seguir.sh <número do envio>   (o número vem na resposta 202 e no painel)
# Cada linha: instante, nó (réplica) e o que o filter fez com o envio, por ordem.
set -euo pipefail
[ $# -eq 1 ] || { echo "Uso: $0 <número do envio>"; exit 1; }
docker compose logs --no-color --timestamps 2>/dev/null | grep -F "$1" \
  | awk -F' [|] ' '{ split($2, t, " "); rest = substr($2, length(t[1]) + 2); printf "%s  %-14s %s\n", t[1], $1, rest }' \
  | sort
