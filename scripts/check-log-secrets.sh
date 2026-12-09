#!/usr/bin/env bash
# Scans log samples for credentials (P8-T03): every line matching scripts/log-secret-patterns.txt, and any
# secret value of .env.local (keys with PASSWORD / SECRET / TOKEN / KEY, values of 8+ characters) found verbatim.
# Prints file, line number and which pattern or key matched, never the line or the value itself.
#
#   scripts/check-log-secrets.sh [file|dir ...]    default: logs/ in the repository root
#
# Exit code 0: nothing found; 1: something found; 2: nothing to scan.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
PATTERNS="$ROOT_DIR/scripts/log-secret-patterns.txt"
ENV_FILE="$ROOT_DIR/.env.local"

targets=("$@")
[ ${#targets[@]} -gt 0 ] || targets=("$ROOT_DIR/logs")
files=()
for t in "${targets[@]}"; do
  if [ -d "$t" ]; then
    while IFS= read -r f; do files+=("$f"); done < <(find "$t" -type f \( -name '*.json' -o -name '*.log' \) | sort)
  elif [ -f "$t" ]; then
    files+=("$t")
  fi
done
if [ ${#files[@]} -eq 0 ]; then
  echo "No log files to scan in: ${targets[*]}" >&2
  exit 2
fi

found=0
lines=0
for f in "${files[@]}"; do
  lines=$((lines + $(wc -l < "$f")))
done

# 1. Credential patterns.
while IFS= read -r pattern; do
  case "$pattern" in '' | '#'*) continue ;; esac
  while IFS= read -r hit; do
    echo "FOUND pattern [$pattern] in ${hit%%:*} line $(printf '%s' "$hit" | cut -d: -f2)"
    found=1
  done < <(grep -n -H -E -- "$pattern" "${files[@]}" | cut -d: -f1,2 || true)
done < "$PATTERNS"

# 2. Literal secret values of .env.local (only key names are printed).
if [ -f "$ENV_FILE" ]; then
  while IFS='=' read -r key value; do
    case "$key" in *PASSWORD* | *SECRET* | *TOKEN* | *_KEY* | *KEY_ID*) ;; *) continue ;; esac
    [ ${#value} -ge 8 ] || continue
    while IFS= read -r hit; do
      echo "FOUND value of $key in ${hit%%:*} line $(printf '%s' "$hit" | cut -d: -f2)"
      found=1
    done < <(grep -n -H -F -- "$value" "${files[@]}" | cut -d: -f1,2 || true)
  done < <(grep -E '^[A-Za-z_][A-Za-z0-9_]*=.+' "$ENV_FILE")
fi

if [ "$found" -eq 0 ]; then
  echo "OK: ${#files[@]} files, $lines lines, no credentials found."
fi
exit "$found"
