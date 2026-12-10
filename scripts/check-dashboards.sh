#!/usr/bin/env bash
# Checks the Grafana dashboards (deploy/grafana/dashboards/*.json, design.md 9.1, P8-T06):
#   - every dashboard has a variable named `application` (the service filter);
#   - no query names a service: the label `application` is only matched against variables
#     (application=~"$application"), never a literal such as application="order";
#   - dashboard uids are unique.
# Run by `./gradlew build` (task checkDashboards). Needs jq.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
DIR="$ROOT_DIR/deploy/grafana/dashboards"
command -v jq >/dev/null || { echo "error: jq is not installed" >&2; exit 1; }

failed=0
for file in "$DIR"/*.json; do
  name="$(basename "$file")"
  if ! jq -e '[.templating.list[]?.name] | index("application")' "$file" >/dev/null; then
    echo "$name: no variable named application" >&2
    failed=1
  fi
  # Queries: Prometheus / Loki `expr` and SQL `rawSql` of every target, also inside rows.
  while IFS= read -r query; do
    if grep -Eq 'application[!=~]{1,2}"[^"$]' <<<"$query"; then
      echo "$name: query names a service instead of using \$application: $query" >&2
      failed=1
    fi
  done < <(jq -r '.. | objects | (.expr?, .rawSql?) | strings' "$file")
done

duplicates="$(jq -r '.uid' "$DIR"/*.json | sort | uniq -d)"
if [ -n "$duplicates" ]; then
  echo "duplicate dashboard uids: $duplicates" >&2
  failed=1
fi

[ "$failed" -eq 0 ] && echo "Dashboards OK ($(ls "$DIR"/*.json | wc -l | tr -d ' ') files)"
exit "$failed"
