{{/*
Service-to-service mTLS (design.md 8.4, P9-T11): this application's certificate from the internal CA of namespace
ct-app (Issuer internal-ca, chart deploy/helm/app-namespace). One certificate for both directions (server and
client), the DNS names of its Service. Callers check only that it comes from the internal CA, not the name (they
reach Pod IPs through Nacos; user decision, 2026-12-13); the token scopes decide what a caller may do.
cert-manager renews it 15 days before it expires and rewrites Secret <name>-tls; the Pod sees the new files (a Secret
volume without subPath) and Spring Boot reloads the SSL bundle (reload-on-update) without a restart.
*/}}
{{- define "library.certificate" -}}
{{- $name := include "library.name" .root -}}
apiVersion: cert-manager.io/v1
kind: Certificate
metadata:
  name: {{ $name }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
spec:
  secretName: {{ $name }}-tls
  commonName: {{ $name }}
  dnsNames:
    - {{ $name }}
    - {{ $name }}.{{ .root.Release.Namespace }}
    - {{ $name }}.{{ .root.Release.Namespace }}.svc
    - {{ $name }}.{{ .root.Release.Namespace }}.svc.cluster.local
  duration: {{ .v.mtls.duration }}
  renewBefore: {{ .v.mtls.renewBefore }}
  usages: [digital signature, key encipherment, server auth, client auth]
  privateKey:
    algorithm: ECDSA
    size: 256
    # Spring Boot reads PKCS#8 PEM keys.
    encoding: PKCS8
    # A new key with every renewal.
    rotationPolicy: Always
  issuerRef:
    group: cert-manager.io
    kind: Issuer
    name: internal-ca
{{- end -}}
