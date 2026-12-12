{{/*
design.md 10.4: KEDA scales the Deployment between the environment's minReplicas and maxReplicas on the triggers of
the application (P9-T09); the behavior is the same for every service. Rendered only when the application has
triggers and the ScaledObject CRD is installed; until then the Deployment keeps minReplicas.
*/}}
{{/* A per-replica threshold times the environment's thresholdFactor, rounded up, at least 1. */}}
{{- define "library.scaledThreshold" -}}
{{ max 1 (mulf .value .v.autoscaling.thresholdFactor | ceil | int) }}
{{- end -}}

{{- define "library.scaledObject" -}}
apiVersion: keda.sh/v1alpha1
kind: ScaledObject
metadata:
  name: {{ include "library.name" .root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  scaleTargetRef:
    {{- if include "library.canaryActive" . }}
    # The canary's Rollout (P9-T10) has the scale subresource; KEDA scales it like a Deployment.
    apiVersion: argoproj.io/v1alpha1
    kind: Rollout
    {{- end }}
    name: {{ include "library.name" .root }}
  minReplicaCount: {{ .v.autoscaling.minReplicas }}
  maxReplicaCount: {{ .v.autoscaling.maxReplicas }}
  advanced:
    horizontalPodAutoscalerConfig:
      behavior:
        # Up: no stabilization, at most double every 30 s.
        scaleUp:
          stabilizationWindowSeconds: 0
          policies:
            - {type: Percent, value: 100, periodSeconds: 30}
        # Down: 5 minutes of stabilization, at most one replica a minute (fewer strategy migrations).
        scaleDown:
          stabilizationWindowSeconds: 300
          policies:
            - {type: Pods, value: 1, periodSeconds: 60}
  triggers:
    {{- range $t := .v.autoscaling.triggers }}
    {{- if eq $t.type "cpu" }}
    - type: cpu
      name: cpu
      metricType: AverageValue
      metadata:
        value: {{ $t.averageValue | quote }}
    {{- else if eq $t.type "prometheus" }}
    - type: prometheus
      name: {{ $t.name }}
      metricType: AverageValue
      metadata:
        serverAddress: {{ $.v.autoscaling.prometheusAddress }}
        query: {{ $t.query | quote }}
        threshold: {{ include "library.scaledThreshold" (dict "value" $t.threshold "v" $.v) | quote }}
        # No data (e.g. no request yet) counts as 0 instead of an error.
        ignoreNullValues: "true"
    {{- else if eq $t.type "kafka" }}
    - type: kafka
      name: {{ printf "%s-lag" ($t.topic | replace "." "-") }}
      metadata:
        bootstrapServers: {{ $.v.autoscaling.kafkaBootstrapServers }}
        topic: {{ $t.topic }}
        consumerGroup: {{ $t.consumerGroup }}
        lagThreshold: {{ include "library.scaledThreshold" (dict "value" $t.lagThreshold "v" $.v) | quote }}
        # Never more replicas than partitions (design.md 10.4: consumers, 6 partitions).
        allowIdleConsumers: "false"
    {{- else }}
    {{- fail (printf "unknown autoscaling trigger type %q (cpu, prometheus, kafka)" $t.type) }}
    {{- end }}
    {{- end }}
{{- end -}}
