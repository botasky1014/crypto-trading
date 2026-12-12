{{- /*
k8s-native experiment (P9-T08): the application's ServiceAccount and what Spring Cloud Kubernetes needs of the
Kubernetes API in its own namespace. The default deployment has no ServiceAccount token at all.
  - configmaps get / list / watch: read the configuration at startup, reload on change (informer). Kubernetes cannot
    narrow list / watch to named ConfigMaps, so every service can read every ConfigMap of the namespace (Nacos gives
    each account its own Data IDs; see docs/experiments/k8s-native.md).
  - services get / list: lb://<name> looks the Service up (load balancer SERVICE mode).
  - pods get: the `kubernetes` health and info contributors; the Lease election waits for its own Pod to be ready.
*/ -}}
{{- define "library.k8sNativeRbac" -}}
{{- $name := include "library.name" .root -}}
apiVersion: v1
kind: ServiceAccount
metadata:
  name: {{ $name }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
automountServiceAccountToken: false
---
apiVersion: rbac.authorization.k8s.io/v1
kind: Role
metadata:
  name: {{ $name }}-k8s-native
  labels:
    {{- include "library.labels" . | nindent 4 }}
rules:
  - apiGroups: [""]
    resources: [configmaps]
    verbs: [get, list, watch]
  - apiGroups: [""]
    resources: [services]
    verbs: [get, list]
  - apiGroups: [""]
    resources: [pods]
    verbs: [get]
  {{- with .v.k8sNative.rules }}
  {{- toYaml . | nindent 2 }}
  {{- end }}
---
apiVersion: rbac.authorization.k8s.io/v1
kind: RoleBinding
metadata:
  name: {{ $name }}-k8s-native
  labels:
    {{- include "library.labels" . | nindent 4 }}
roleRef:
  apiGroup: rbac.authorization.k8s.io
  kind: Role
  name: {{ $name }}-k8s-native
subjects:
  - kind: ServiceAccount
    name: {{ $name }}
{{- end -}}
