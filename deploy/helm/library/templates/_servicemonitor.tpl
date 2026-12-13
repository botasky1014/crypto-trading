{{/*
Automatic onboarding (key scenario 11, P8-T07 in Compose): Prometheus (kube-prometheus-stack, P9-T07) finds every
application through its ServiceMonitor instead of deploy/compose/prometheus/targets/*.json. Rendered only when the
ServiceMonitor CRD is installed.
*/}}
{{- define "library.serviceMonitor" -}}
apiVersion: monitoring.coreos.com/v1
kind: ServiceMonitor
metadata:
  name: {{ include "library.name" .root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  selector:
    matchLabels:
      {{- include "library.selector" .root | nindent 6 }}
  endpoints:
    - port: {{ (first .v.ports).name }}
      path: {{ .v.metrics.path }}
      interval: 15s
      {{- if include "library.mtlsServer" . }}
      # mTLS (P9-T11): HTTPS without a client certificate; the server certificate is checked against the internal CA
      # (ca.crt of the application's own Secret) and its Service name.
      scheme: https
      tlsConfig:
        ca:
          secret: {name: {{ include "library.name" .root }}-tls, key: ca.crt}
        serverName: {{ include "library.name" .root }}
      {{- end }}
      # The metrics carry their own `application` and `instance` tags (libs/common-observability).
      honorLabels: true
      relabelings:
        # `up{application=...}` as in Compose (the target labels of targets/*.json): the Pod label
        # app.kubernetes.io/name, which is spring.application.name.
        - sourceLabels: [__meta_kubernetes_pod_label_app_kubernetes_io_name]
          targetLabel: application
{{- end -}}
