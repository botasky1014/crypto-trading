{{/* design.md 10.3: a PodDisruptionBudget when there are at least 2 replicas. */}}
{{- define "library.pdb" -}}
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata:
  name: {{ include "library.name" .root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  maxUnavailable: 1
  selector:
    matchLabels:
      {{- include "library.selector" .root | nindent 6 }}
{{- end -}}
