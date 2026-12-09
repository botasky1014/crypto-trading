#!/usr/bin/env bash
# Fails when code still carries an audit marker comment (P6-T04): every audited change uses @Audited
# (libs/common-audit) since P6, so the AUDIT marker comments of P1-P5 must all be gone.
#
#   scripts/check-no-audit-markers.sh
#
# Scans the files git knows about (tracked plus new, not ignored files), like check-no-chinese.sh.
# Markdown documents may describe the marker; this script names it without spelling it out.
# Prints "file:line: text" for every hit and exits with 1; exits with 0 when nothing is found.
set -euo pipefail

cd "$(dirname "$0")/.."

marker='// ''AUDIT:'
found=0
while IFS= read -r -d '' file; do
  case "$file" in
    *.md) continue ;;
  esac
  [[ -f "$file" ]] || continue
  if hits=$(grep -nF -- "$marker" "$file"); then
    while IFS= read -r hit; do
      echo "$file:$hit"
    done <<<"$hits"
    found=1
  fi
done < <(git ls-files -z --cached --others --exclude-standard)

if [[ $found -eq 1 ]]; then
  echo "Audit marker comments found: replace them with @Audited (libs/common-audit, design.md 5.9.3)." >&2
  exit 1
fi
