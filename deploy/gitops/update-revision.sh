#!/usr/bin/env bash
# Points every environment of a GitOps repository checkout at a commit of the main repository (P9-T05). Run by CI
# (.github/workflows/ci.yml, job gitops) after the images of that commit are in GHCR; it only edits files, the job
# commits and pushes.
#
#   deploy/gitops/update-revision.sh <GitOps checkout> <commit SHA>
#
# Run from a full clone of the main repository (git history needed). Per envs/<env>.yaml:
#   - revision: set to the commit, unless the file already has a newer one (CI runs may finish out of order: a
#     commit that is an ancestor of the current revision is older and leaves it alone). A revision that is not in
#     the history at all (main was rewritten, e.g. a force push over an amended commit) is replaced;
#   - postgresTag: set to <deploy/postgres/VERSION>-<commit> only when VERSION changed, because a new image name
#     makes CloudNativePG restart PostgreSQL.
# Prints what changed; prints nothing when nothing changed.
set -euo pipefail

die() { echo "error: $*" >&2; exit 1; }

[ $# -eq 2 ] || die "usage: $0 <GitOps checkout> <commit SHA>"
gitops="$1"
sha="$2"
ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
[[ "$sha" =~ ^[0-9a-f]{40}$ ]] || die "not a full commit SHA: $sha"
git -C "$ROOT_DIR" cat-file -e "$sha^{commit}" 2>/dev/null || die "commit $sha is not in $ROOT_DIR"

# Value of a top-level `key: "value"` line (quotes optional).
get() { sed -n "s/^$1: *\"\{0,1\}\([^\"]*\)\"\{0,1\} *$/\1/p" "$2" | head -1; }
set_value() { sed -i.bak "s/^$1: .*/$1: \"$2\"/" "$3" && rm -f "$3.bak"; }

for file in "$gitops"/envs/*.yaml; do
  env_name="$(basename "$file" .yaml)"
  current="$(get revision "$file")"
  if [ "$current" = "$sha" ]; then
    continue
  fi
  if [ -n "$current" ] && git -C "$ROOT_DIR" merge-base --is-ancestor "$sha" "$current" 2>/dev/null; then
    echo "$env_name: keeps revision $current ($sha is older)" >&2
    continue
  fi
  set_value revision "$sha" "$file"
  echo "$env_name: revision $sha"
  version="$(git -C "$ROOT_DIR" show "$sha:deploy/postgres/VERSION" | tr -d '[:space:]')"
  tag="$(get postgresTag "$file")"
  if [ "${tag%-*}" != "$version" ]; then
    set_value postgresTag "$version-$sha" "$file"
    echo "$env_name: postgresTag $version-$sha"
  fi
done
