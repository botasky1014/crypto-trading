{{/*
design.md 10.4: KEDA scales the Deployment between the environment's minReplicas and maxReplicas on the triggers of
the application (P9-T09); the behavior is the same for every service. Rendered only when the application has
triggers and the ScaledObject CRD is installed; until then the Deployment keeps minReplicas.
*/}}
{{- define "library.scaledObject" -}}
apiVersion: keda.sh/v1alpha1
kind: ScaledObject
metadata:
  name: {{ include "library.name" .root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  scaleTargetRef:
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
    {{- toYaml .v.autoscaling.triggers | nindent 4 }}
{{- end -}}
