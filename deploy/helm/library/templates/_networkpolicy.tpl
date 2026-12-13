{{/*
NetworkPolicy of one application (design.md 8.4, P9-T11). Namespace ct-app denies everything by default and allows
DNS (chart deploy/helm/app-namespace); this policy adds what the application needs, from its values:

  ingress  from the applications in `networkPolicy.from` (design.md 7.2 callers and the gateway), from the namespaces
           in `networkPolicy.fromNamespaces` (Envoy Gateway), and from ct-obs to the HTTP port (Prometheus) when the
           application has metrics; all ports of the application;
  egress   to the other applications of ct-app (their own ingress decides), to the middleware of ct-infra (the ports
           of library.middlewarePorts) and the OTel Collector of ct-obs for Spring applications, to the internet on
           port 443 when `networkPolicy.internet` (only order, market-data and ledger: Alpaca), and to the Kubernetes
           API when the k8s-native experiment is on.

`ingress` / `egress` are further raw rules of networking.k8s.io/v1, appended.
*/}}
{{- define "library.middlewarePorts" -}}
# PostgreSQL, Redis, Kafka (bootstrap and brokers), Nacos (HTTP and gRPC), Vault, Keycloak, Apicurio.
- {protocol: TCP, port: 5432}
- {protocol: TCP, port: 6379}
- {protocol: TCP, port: 9092}
- {protocol: TCP, port: 8848}
- {protocol: TCP, port: 9848}
- {protocol: TCP, port: 8200}
- {protocol: TCP, port: 8180}
- {protocol: TCP, port: 8080}
{{- end -}}

{{/* Address ranges that are not the internet: Pods, Services, the Docker / EC2 networks and link-local. */}}
{{- define "library.privateRanges" -}}
- 10.0.0.0/8
- 172.16.0.0/12
- 192.168.0.0/16
- 169.254.0.0/16
{{- end -}}

{{- define "library.networkPolicy" -}}
{{- $v := .v -}}
{{- $np := $v.networkPolicy -}}
{{- $http := first $v.ports -}}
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
    {{- with $np.from }}
    - from:
        - podSelector:
            matchExpressions:
              - {key: app.kubernetes.io/name, operator: In, values: {{ toJson . }}}
    {{- end }}
    {{- with $np.fromNamespaces }}
    - from:
        - namespaceSelector:
            matchExpressions:
              - {key: kubernetes.io/metadata.name, operator: In, values: {{ toJson . }}}
    {{- end }}
    {{- if $v.metrics.enabled }}
    # Prometheus (kube-prometheus-stack, P9-T07) scrapes /actuator/prometheus.
    - from:
        - namespaceSelector:
            matchLabels: {kubernetes.io/metadata.name: ct-obs}
      ports:
        - {protocol: TCP, port: {{ $http.port }}}
    {{- end }}
    {{- with $np.ingress }}
    {{- toYaml . | nindent 4 }}
    {{- end }}
  egress:
    # The other applications of the namespace; their own policies decide whether they accept the call.
    - to:
        - podSelector: {}
    {{- if eq $v.runtime "spring" }}
    {{- if $v.platform }}
    - to:
        - namespaceSelector:
            matchLabels: {kubernetes.io/metadata.name: ct-infra}
      ports:
        {{- include "library.middlewarePorts" . | nindent 8 }}
    {{- end }}
    # Traces to the OTel Collector (OTLP gRPC / HTTP).
    - to:
        - namespaceSelector:
            matchLabels: {kubernetes.io/metadata.name: ct-obs}
          podSelector:
            matchLabels: {app.kubernetes.io/name: opentelemetry-collector}
      ports:
        - {protocol: TCP, port: 4317}
        - {protocol: TCP, port: 4318}
    {{- end }}
    {{- if $np.internet }}
    # Alpaca (https://*.alpaca.markets, REST and WebSocket): the internet on 443, not the private networks.
    - to:
        - ipBlock:
            cidr: 0.0.0.0/0
            except:
              {{- include "library.privateRanges" . | nindent 14 }}
      ports:
        - {protocol: TCP, port: 443}
    {{- end }}
    {{- if include "library.k8sNativeActive" . }}
    # k8s-native: the Kubernetes API (Service kubernetes 443, the node's API server 6443 after DNAT).
    - to:
        {{- range (include "library.privateRanges" . | fromYamlArray) }}
        - ipBlock: {cidr: {{ . }}}
        {{- end }}
      ports:
        - {protocol: TCP, port: 443}
        - {protocol: TCP, port: 6443}
    {{- end }}
    {{- with $np.egress }}
    {{- toYaml . | nindent 4 }}
    {{- end }}
{{- end -}}
