{{/* P9-T11: the application's own ingress / egress rules (default deny is a namespace policy of that task). */}}
{{- define "library.networkPolicy" -}}
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata:
  name: {{ include "library.name" .root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  podSelector:
    matchLabels:
      {{- include "library.selector" .root | nindent 6 }}
  policyTypes: [Ingress, Egress]
  ingress:
    {{- toYaml .v.networkPolicy.ingress | nindent 4 }}
  egress:
    {{- toYaml .v.networkPolicy.egress | nindent 4 }}
{{- end -}}
