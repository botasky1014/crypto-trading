{{/*
Effective values of the application: library defaults <- chart values <- environment file (see library.defaults).
Returns YAML; use: $v := include "library.values" . | fromYaml
*/}}
{{- define "library.values" -}}
{{- $v := include "library.defaults" . | fromYaml -}}
{{- $chart := omit (deepCopy .Values) "services" "image" "secretsChecksum" "autoscalingThresholdFactor" -}}
{{- $v = mergeOverwrite $v $chart -}}
{{- with .Values.image }}{{ $v = mergeOverwrite $v (dict "image" (deepCopy .)) }}{{ end -}}
{{- with .Values.secretsChecksum }}{{ $_ := set $v "secretsChecksum" . }}{{ end -}}
{{- with .Values.autoscalingThresholdFactor }}{{ $_ := set $v.autoscaling "thresholdFactor" . }}{{ end -}}
{{- $env := index (.Values.services | default dict) .Chart.Name | default dict -}}
{{- $v = mergeOverwrite $v (deepCopy $env) -}}
{{- toYaml $v -}}
{{- end -}}

{{/* The application's name: the chart name = Deployment = Service = spring.application.name. */}}
{{- define "library.name" -}}
{{ .Chart.Name }}
{{- end -}}

{{- define "library.selector" -}}
app.kubernetes.io/name: {{ include "library.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{/* Labels of every resource. `v` is the effective values. */}}
{{- define "library.labels" -}}
{{ include "library.selector" .root }}
app.kubernetes.io/part-of: crypto-trading
app.kubernetes.io/version: {{ .v.image.tag | quote }}
app.kubernetes.io/managed-by: {{ .root.Release.Service }}
helm.sh/chart: {{ .root.Chart.Name }}-{{ .root.Chart.Version }}
{{- end -}}

{{/* KEDA owns the replicas when the application has triggers and KEDA is installed. */}}
{{- define "library.kedaActive" -}}
{{- if and .v.autoscaling.triggers (.root.Capabilities.APIVersions.Has "keda.sh/v1alpha1/ScaledObject") }}true{{ end -}}
{{- end -}}

{{/*
Platform addresses (namespace ct-infra, P9-T03; ct-obs, P9-T07). The Nacos common.yaml of k3d has the Redis, Kafka,
Apicurio and OTLP addresses; these are the settings a service reads before it can reach Nacos, or that the
application*.yml files fix for Compose (localhost).
*/}}
{{- define "library.platformEnv" -}}
{{- $keycloak := "http://keycloak.ct-infra:8180/realms/crypto-trading/protocol/openid-connect" -}}
{{- $alpacaTarget := .v.alpaca.target -}}
{{- range .v.platform }}
{{- if eq . "nacos" }}
- {name: NACOS_SERVER_ADDR, value: "nacos.ct-infra:8848"}
{{- else if eq . "vault" }}
- {name: VAULT_ADDR, value: "http://vault.ct-infra:8200"}
{{- else if eq . "database" }}
- {name: DB_HOST, value: postgres-rw.ct-infra}
# Every replica keeps its own pool: 5 connections at most, 1 when idle (user decision, 2026-12-12, P9-T09), so
# scaling out does not exhaust PostgreSQL (10 each, idle included, got it OOMKilled). Compose keeps application.yml's.
- {name: SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE, value: "5"}
- {name: SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE, value: "1"}
{{- else if eq . "keycloak" }}
# Tokens carry the public issuer (KC_HOSTNAME of deploy/helm/infra: Envoy Gateway's /auth, P9-T06); the keys and
# the token endpoint are fetched inside the cluster. With both set, Spring Boot checks `iss` and reads the keys from
# here. The OpenAPI documents take the browser's authorization URL from the issuer as well.
- {name: SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUERURI, value: "https://localhost:8443/auth/realms/crypto-trading"}
- {name: SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI, value: "{{ $keycloak }}/certs"}
- {name: CRYPTOTRADING_INTERNALCLIENT_TOKENURI, value: "{{ $keycloak }}/token"}
{{- else if eq . "alpaca" }}
{{- if eq $alpacaTarget "mock" }}
# Profile `mock` (application-mock.yml points at localhost): the alpaca-mock Service of this namespace. The host
# name alpaca-mock is in alpaca.mock-hosts.
- {name: ALPACA_TARGET, value: mock}
- {name: ALPACA_TRADINGURL, value: "http://alpaca-mock:8099"}
- {name: ALPACA_DATAURL, value: "http://alpaca-mock:8099"}
- {name: ALPACA_MARKETDATASTREAMURL, value: "ws://alpaca-mock:8098/v1beta3/crypto/us"}
- {name: ALPACA_TRADEUPDATESSTREAMURL, value: "ws://alpaca-mock:8098/stream"}
{{- else if eq $alpacaTarget "paper" }}
# Profile `paper` (application-paper.yml): the starter's default paper and market data endpoints (P9-T14). No URL
# variables here: they would win over the profile. AlpacaLiveGuard still refuses anything but paper at startup.
- {name: ALPACA_TARGET, value: paper}
{{- else }}
{{- fail (printf "alpaca.target must be mock or paper, not %q" $alpacaTarget) }}
{{- end }}
{{- else if eq . "otlp" }}
- {name: OTEL_TRACES_ENDPOINT, value: "http://otel-collector.ct-obs:4318/v1/traces"}
{{- else }}
{{- fail (printf "unknown platform group %q" .) }}
{{- end }}
{{- end }}
{{- end -}}

{{/* Argo Rollouts runs the canary when the application asks for it and the Rollout CRD is installed (P9-T10). */}}
{{- define "library.canaryActive" -}}
{{- if and .v.canary.enabled (.root.Capabilities.APIVersions.Has "argoproj.io/v1alpha1/Rollout") }}true{{ end -}}
{{- end -}}

{{/* mTLS applies to this application (switched on, and the chart is a server or a client), P9-T11. */}}
{{- define "library.mtlsActive" -}}
{{- if and .v.mtls.enabled (ne .v.mtls.role "none") }}true{{ end -}}
{{- end -}}

{{/* The application serves HTTPS with its certificate (mTLS active, role server). */}}
{{- define "library.mtlsServer" -}}
{{- if and (include "library.mtlsActive" .) (eq .v.mtls.role "server") }}true{{ end -}}
{{- end -}}

{{/*
Environment of mTLS (P9-T11): the PEM bundle `internal` from the Secret volume, reloaded when cert-manager renews it,
and crypto-trading.tls.bundle, which turns on libs/common-web's InternalTls (the same certificate as bundle
internal-dynamic, without host name checks, for the internal REST clients, the gRPC server and client and the gateway).
*/}}
{{- define "library.mtlsEnv" -}}
{{- $dir := "/etc/crypto-trading/tls" -}}
- {name: SPRING_SSL_BUNDLE_PEM_INTERNAL_KEYSTORE_CERTIFICATE, value: "file:{{ $dir }}/tls.crt"}
- {name: SPRING_SSL_BUNDLE_PEM_INTERNAL_KEYSTORE_PRIVATEKEY, value: "file:{{ $dir }}/tls.key"}
- {name: SPRING_SSL_BUNDLE_PEM_INTERNAL_TRUSTSTORE_CERTIFICATE, value: "file:{{ $dir }}/ca.crt"}
- {name: SPRING_SSL_BUNDLE_PEM_INTERNAL_RELOADONUPDATE, value: "true"}
- {name: CRYPTOTRADING_TLS_BUNDLE, value: internal}
{{- if include "library.mtlsServer" . }}
- {name: SERVER_SSL_BUNDLE, value: internal}
# A client certificate is checked when one is sent (callers of /internal/**); probes, Prometheus and the gateway's
# user requests come without (only the gateway sends one, as every caller does).
- {name: SERVER_SSL_CLIENTAUTH, value: want}
# Callers find https through the load balancer (Nacos metadata secure=true).
- {name: SPRING_CLOUD_NACOS_DISCOVERY_SECURE, value: "true"}
{{- end }}
{{- range $name, $value := .v.mtls.env }}
- {name: {{ $name }}, value: {{ $value | quote }}}
{{- end }}
{{- end -}}

{{/* The k8s-native experiment applies to this application (switched on and available). */}}
{{- define "library.k8sNativeActive" -}}
{{- if and .v.k8sNative.enabled .v.k8sNative.available }}true{{ end -}}
{{- end -}}

{{/* Everything of one application. */}}
{{- define "library.all" -}}
{{- $v := include "library.values" . | fromYaml -}}
{{- $ctx := dict "root" . "v" $v -}}
{{- if not $v.image.tag }}{{ fail "image.tag is required (environment file or --set image.tag=...)" }}{{ end -}}
{{- if not $v.ports }}{{ fail "ports must list at least the HTTP port" }}{{ end -}}
{{ include "library.deployment" $ctx }}
---
{{ include "library.service" $ctx }}
{{- if and $v.metrics.enabled (.Capabilities.APIVersions.Has "monitoring.coreos.com/v1/ServiceMonitor") }}
---
{{ include "library.serviceMonitor" $ctx }}
{{- end }}
{{- if ge (int $v.autoscaling.minReplicas) 2 }}
---
{{ include "library.pdb" $ctx }}
{{- end }}
{{- if include "library.canaryActive" $ctx }}
---
{{ include "library.analysisTemplate" $ctx }}
{{- end }}
{{- if include "library.kedaActive" $ctx }}
---
{{ include "library.scaledObject" $ctx }}
{{- end }}
{{- if include "library.k8sNativeActive" $ctx }}
---
{{ include "library.k8sNativeRbac" $ctx }}
{{- end }}
{{- if include "library.mtlsActive" $ctx }}
---
{{ include "library.certificate" $ctx }}
{{- end }}
{{- if $v.networkPolicy.enabled }}
---
{{ include "library.networkPolicy" $ctx }}
{{- end }}
{{- end -}}
