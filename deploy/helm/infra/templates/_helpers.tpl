{{/* Labels of every resource; `component` is the middleware name. */}}
{{- define "infra.labels" -}}
app.kubernetes.io/name: {{ .component }}
app.kubernetes.io/part-of: crypto-trading
app.kubernetes.io/managed-by: Helm
{{- end -}}

{{- define "infra.selector" -}}
app.kubernetes.io/name: {{ .component }}
{{- end -}}

{{/*
Environment variables from Secret infra-secrets, one per key, same name as in .env.local.
Usage: include "infra.secretEnv" (dict "root" $ "keys" (list "A" "B"))
*/}}
{{- define "infra.secretEnv" -}}
{{- range .keys }}
- name: {{ . }}
  valueFrom:
    secretKeyRef:
      name: {{ $.root.Values.infra.secretName }}
      key: {{ . }}
{{- end }}
{{- end -}}

{{/*
Name of an init Job: <name>-<hash of what it runs (script, inputs, image) and of the secret values>. A Job is immutable, so a changed script,
input or password makes a new Job (Helm removes the old one) and an unchanged one is not run again.
infra.secretsChecksum is set by install-infra.sh (hash of the values in Secret infra-secrets).
Usage: include "infra.jobName" (dict "root" $ "name" "postgres-init" "content" $someString)
*/}}
{{- define "infra.jobName" -}}
{{ .name }}-{{ printf "%s\n%s" .content (.root.Values.infra.secretsChecksum | default "") | sha256sum | trunc 8 }}
{{- end -}}

{{/* Shell lines that install bash, curl and jq in the tools image (Alpine). */}}
{{- define "infra.toolsSetup" -}}
apk add --no-cache --quiet bash curl jq >/dev/null
{{- end -}}

{{/* Pod security for the middleware containers that run as a non-root user. */}}
{{- define "infra.restricted" -}}
allowPrivilegeEscalation: false
capabilities:
  drop: [ALL]
{{- end -}}
