#!/usr/bin/env bash
# Renders every chart of deploy/helm and validates the result with kubeconform (P9-T04; P9-T07: also the official
# charts of deploy/helm/observability with their values): the Kubernetes version of
# deploy/k3d/cluster.yaml, CRDs (ServiceMonitor, ScaledObject, Rollout, CloudNativePG, Strimzi) from datreeio/CRDs-catalog.
# The application charts are rendered twice: with the environment file as it is, and with everything optional
# switched on (ServiceMonitor, ScaledObject, PodDisruptionBudget, NetworkPolicy; P9-T10 the canary's Rollout and
# AnalysisTemplate; P9-T11 mTLS: Certificate and the HTTPS settings) so those templates are checked
# before their operators are installed, the k8s-native experiment (P9-T08) switched on (ServiceAccount, Role,
# RoleBinding; the ConfigMaps of deploy/helm/k8s-native) and the real paper account as Alpaca target (P9-T14).
#
#   deploy/helm/check-charts.sh [--env local|ec2]
#
# Needs helm and kubeconform (brew install kubeconform), and network access: kubeconform downloads the JSON schemas.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
HELM_DIR="$ROOT_DIR/deploy/helm"
# Kubernetes version of the k3s image in deploy/k3d/cluster.yaml (rancher/k3s:v1.37.3-k3s1).
K8S_VERSION="$(sed -n 's/.*rancher\/k3s:v\([0-9.]*\)-k3s.*/\1/p' "$ROOT_DIR/deploy/k3d/cluster.yaml" | head -1)"
CRD_SCHEMAS='https://raw.githubusercontent.com/datreeio/CRDs-catalog/main/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json'

die() { echo "error: $*" >&2; exit 1; }

environment=local
while [ $# -gt 0 ]; do
  case "$1" in
    --env) [ $# -ge 2 ] || die "--env needs a value"; environment="$2"; shift ;;
    -h|--help) sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
  shift
done
VALUES_FILE="$HELM_DIR/values-$environment.yaml"
[ -f "$VALUES_FILE" ] || die "$VALUES_FILE not found"
[ -n "$K8S_VERSION" ] || die "no k3s version in deploy/k3d/cluster.yaml"
for tool in helm kubeconform; do
  command -v "$tool" >/dev/null || die "$tool is not installed"
done

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# Values that switch on every optional template of the library chart, for each application.
all_on="$work/all-on.yaml"
echo "services:" >"$all_on"
for chart in "$HELM_DIR"/apps/*/; do
  cat >>"$all_on" <<EOF
  $(basename "$chart"):
    autoscaling:
      minReplicas: 2
      maxReplicas: 3
    k8sNative:
      enabled: true
    networkPolicy:
      enabled: true
      ingress: [{from: [{podSelector: {}}]}]
      egress: [{to: [{namespaceSelector: {}}]}]
    mtls:
      enabled: true
    podAnnotations:
      crypto-trading/rolled-at: "20261213T000000Z"
    alpaca:
      target: paper
EOF
done

rendered="$work/rendered.yaml"
helm template infra "$HELM_DIR/infra" --namespace ct-infra --values "$VALUES_FILE" 2>/dev/null >>"$rendered" \
  || die "helm template failed: infra"
# Entry point (P9-T06): cert-manager, Envoy Gateway and Gateway API resources (schemas from the CRDs catalog).
helm template ingress "$HELM_DIR/ingress" --namespace envoy-gateway-system >>"$rendered" \
  || die "helm template failed: ingress"
# Namespace ct-app (P9-T11): default deny and the internal CA, with both switched on whatever the environment says.
helm template app-namespace "$HELM_DIR/app-namespace" --namespace ct-app --values "$VALUES_FILE" \
  --set networkPolicy.enabled=true --set mtls.enabled=true >>"$rendered" \
  || die "helm template failed: app-namespace"
# k8s-native experiment (P9-T08): the ConfigMaps.
helm template k8s-native "$HELM_DIR/k8s-native" --namespace ct-app 2>/dev/null >>"$rendered" \
  || die "helm template failed: k8s-native"
for chart in "$HELM_DIR"/apps/*/; do
  app="$(basename "$chart")"
  helm dependency build "$chart" >/dev/null
  common=(--namespace ct-app --values "$VALUES_FILE" --set image.tag=check --set secretsChecksum=check)
  helm template "$app" "$chart" "${common[@]}" >>"$rendered" || die "helm template failed: $app"
  helm template "$app" "$chart" "${common[@]}" --values "$all_on" \
    --api-versions keda.sh/v1alpha1/ScaledObject --api-versions monitoring.coreos.com/v1/ServiceMonitor \
    --api-versions argoproj.io/v1alpha1/Rollout \
    >>"$rendered" || die "helm template failed: $app (all optional resources)"
done

# Observability (P9-T07): this chart's own resources and Applications, then each official chart with the values the
# Application gives it (values/<name>.yaml of the chart, plus the environment's observability.values.<name>).
obs="$HELM_DIR/observability"
helm template observability "$obs" --namespace ct-obs --values "$VALUES_FILE" >"$work/observability.yaml" 2>/dev/null \
  || die "helm template failed: observability"
cat "$work/observability.yaml" >>"$rendered"
# Each Application: name, repoURL, chart, version and its values (the valuesObject block) into one file per chart.
awk -v dir="$work" '
  /^kind: Application$/ { app = 1; name = ""; next }
  app && /^  name: / && name == "" { name = $2 }
  app && /^    repoURL: / { repo = $2 }
  app && /^    chart: / { chart = $2 }
  app && /^    targetRevision: / { version = $2; gsub(/"/, "", version) }
  app && /^      valuesObject:$/ { file = dir "/values-" name ".yaml"; print name, repo, chart, version >> (dir "/charts.txt"); inv = 1; next }
  inv && /^        / { sub(/^        /, ""); print > file; next }
  inv { inv = 0; app = 0 }
' "$work/observability.yaml"
while read -r name repo chart version; do
  helm template "$name" "$chart" --repo "$repo" --version "$version" --namespace ct-obs \
    --values "$work/values-$name.yaml" >>"$rendered" 2>"$work/err" || { cat "$work/err" >&2; die "helm template failed: $chart"; }
done <"$work/charts.txt"

# The App of Apps (initial content of the GitOps repository, deploy/gitops), with a revision so it renders children.
gitops="$ROOT_DIR/deploy/gitops"
helm template root "$gitops/apps" --namespace argocd --values "$gitops/envs/$environment.yaml" \
  --set revision=0000000000000000000000000000000000000000 --set postgresTag=check-0 \
  --set 'optionalApps={observability-probe}' --set k8sNative=true --set alpacaTarget=paper >>"$rendered" \
  || die "helm template failed: deploy/gitops/apps"
{ echo "---"; cat "$gitops/bootstrap/root-$environment.yaml"; } >>"$rendered"

echo "Kubernetes $K8S_VERSION, environment $environment:"
grep '^kind:' "$rendered" | sort | uniq -c
kubeconform -strict -summary -kubernetes-version "$K8S_VERSION" \
  -schema-location default -schema-location "$CRD_SCHEMAS" "$rendered"
