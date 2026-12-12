{{/*
design.md 10.3 (P9-T10): the checks of a canary step. Argo Rollouts queries Prometheus every `interval`, `count`
times; a measurement whose successCondition is false fails the analysis at once (failureLimit 0) and the Rollout
aborts: the new Pods are scaled down, the stable version keeps all replicas.
*/}}
{{- define "library.analysisTemplate" -}}
apiVersion: argoproj.io/v1alpha1
kind: AnalysisTemplate
metadata:
  name: {{ include "library.name" .root }}-canary
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  args:
    - name: canary-hash
  metrics:
    {{- range $m := .v.canary.metrics }}
    - name: {{ $m.name }}
      interval: {{ $.v.canary.interval }}
      count: {{ $.v.canary.count }}
      failureLimit: 0
      successCondition: {{ $m.successCondition | quote }}
      provider:
        prometheus:
          address: {{ $.v.autoscaling.prometheusAddress }}
          query: {{ $m.query | quote }}
    {{- end }}
{{- end -}}
