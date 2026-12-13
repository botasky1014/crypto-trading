{{- define "library.service" -}}
{{- $tls := include "library.mtlsServer" . -}}
apiVersion: v1
kind: Service
metadata:
  name: {{ include "library.name" .root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
    {{- if $tls }}
    # mTLS (P9-T11): Spring Cloud Kubernetes builds https URLs for Services labelled secured (k8s-native experiment).
    secured: "true"
    {{- end }}
spec:
  selector:
    {{- include "library.selector" .root | nindent 4 }}
  ports:
    {{- range .v.ports }}
    {{- /* With mTLS every port speaks TLS, so a plain-text protocol hint such as kubernetes.io/h2c no longer holds. */}}
    {{- $appProtocol := eq $tls "true" | ternary .tlsAppProtocol .appProtocol }}
    - {name: {{ .name }}, port: {{ .port }}, targetPort: {{ .name }}, protocol: TCP{{ with $appProtocol }}, appProtocol: {{ . }}{{ end }}}
    {{- end }}
{{- end -}}
