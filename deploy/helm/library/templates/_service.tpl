{{- define "library.service" -}}
apiVersion: v1
kind: Service
metadata:
  name: {{ include "library.name" .root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  selector:
    {{- include "library.selector" .root | nindent 4 }}
  ports:
    {{- range .v.ports }}
    - {name: {{ .name }}, port: {{ .port }}, targetPort: {{ .name }}, protocol: TCP{{ with .appProtocol }}, appProtocol: {{ . }}{{ end }}}
    {{- end }}
{{- end -}}
