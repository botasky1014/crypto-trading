{{- define "library.deployment" -}}
{{- $root := .root -}}
{{- $v := .v -}}
{{- $http := first $v.ports -}}
{{- $canary := include "library.canaryActive" . -}}
{{- if $canary }}
apiVersion: argoproj.io/v1alpha1
kind: Rollout
{{- else }}
apiVersion: apps/v1
kind: Deployment
{{- end }}
metadata:
  name: {{ include "library.name" $root }}
  labels:
    {{- include "library.labels" . | nindent 4 }}
    {{- if has "alpaca" $v.platform }}
    # Which Alpaca this workload connects to (P9-T14): kubectl get deploy -L crypto-trading/alpaca-target
    crypto-trading/alpaca-target: {{ $v.alpaca.target }}
    {{- end }}
spec:
  {{- if not (include "library.kedaActive" .) }}
  replicas: {{ $v.autoscaling.minReplicas }}
  {{- end }}
  revisionHistoryLimit: 3
  selector:
    matchLabels:
      {{- include "library.selector" $root | nindent 6 }}
  strategy:
    {{- if $canary }}
    # design.md 10.3 (P9-T10): a share of the replicas on the new version, analysis, then all (values `canary`).
    canary:
      maxSurge: 1
      maxUnavailable: 0
      steps:
        - setWeight: {{ $v.canary.weight }}
        - analysis:
            templates:
              - templateName: {{ include "library.name" $root }}-canary
            args:
              - name: canary-hash
                valueFrom: {podTemplateHashValue: Latest}
    {{- else }}
    type: RollingUpdate
    # design.md 10.5: start the new Pod and wait for its readiness before stopping an old one.
    rollingUpdate:
      maxSurge: 1
      maxUnavailable: 0
    {{- end }}
  template:
    metadata:
      labels:
        {{- include "library.labels" . | nindent 8 }}
      {{- if or $v.secretsChecksum $v.podAnnotations }}
      annotations:
        {{- with $v.secretsChecksum }}
        checksum/secrets: {{ . | quote }}
        {{- end }}
        {{- range $key, $value := $v.podAnnotations }}
        {{ $key }}: {{ $value | quote }}
        {{- end }}
      {{- end }}
    spec:
      {{- if include "library.k8sNativeActive" . }}
      # k8s-native: Spring Cloud Kubernetes reads ConfigMaps, Services (and a Lease) with this account's token.
      serviceAccountName: {{ include "library.name" $root }}
      automountServiceAccountToken: true
      {{- else }}
      # Named explicitly: when an apply drops serviceAccountName, the API server copies it back from the deprecated
      # serviceAccount field, and switching off k8s-native would leave Pods pointing at a deleted account.
      serviceAccountName: default
      automountServiceAccountToken: false
      {{- end }}
      enableServiceLinks: false
      terminationGracePeriodSeconds: {{ $v.terminationGracePeriodSeconds }}
      securityContext:
        runAsNonRoot: true
        # The Jib images (Eclipse Temurin on Ubuntu) run as root by default; 1000 is the image's `ubuntu` user.
        # nginx-unprivileged (web) is 101 already.
        runAsUser: {{ eq $v.runtime "nginx" | ternary 101 1000 }}
        runAsGroup: {{ eq $v.runtime "nginx" | ternary 101 1000 }}
        {{- if include "library.mtlsActive" . }}
        # The certificate Secret's files (mode 0440) belong to this group, so the process can read its key (P9-T11).
        fsGroup: 1000
        {{- end }}
        seccompProfile: {type: RuntimeDefault}
      containers:
        - name: {{ include "library.name" $root }}
          image: "{{ $v.image.registry }}/{{ include "library.name" $root }}:{{ $v.image.tag }}"
          imagePullPolicy: {{ $v.image.pullPolicy }}
          ports:
            {{- range $v.ports }}
            - {name: {{ .name }}, containerPort: {{ .port }}, protocol: TCP}
            {{- end }}
          {{- $env := include "library.platformEnv" . | trim }}
          {{- $mtlsEnv := eq (include "library.mtlsActive" .) "true" | ternary (include "library.mtlsEnv" . | trim) "" }}
          {{- if or $env $mtlsEnv $v.secretEnv $v.env (include "library.k8sNativeActive" .) }}
          env:
            {{- if include "library.k8sNativeActive" . }}
            - {name: SPRING_PROFILES_INCLUDE, value: k8s-native}
            {{- end }}
            {{- with $env }}
            {{- . | nindent 12 }}
            {{- end }}
            {{- with $mtlsEnv }}
            {{- . | nindent 12 }}
            {{- end }}
            {{- range $v.secretEnv }}
            - name: {{ . }}
              valueFrom:
                secretKeyRef: {name: app-secrets, key: {{ . }}}
            {{- end }}
            {{- range $name, $value := $v.env }}
            - {name: {{ $name }}, value: {{ $value | quote }}}
            {{- end }}
          {{- end }}
          {{- if eq $v.runtime "spring" }}
          {{- $scheme := eq (include "library.mtlsServer" .) "true" | ternary "HTTPS" "HTTP" }}
          # Spring Boot's probe groups (management.endpoint.health.probes.enabled, libs/common-observability). With
          # mTLS over HTTPS; the kubelet sends no client certificate and does not check the server's.
          startupProbe:
            httpGet: {path: /actuator/health/readiness, port: {{ $http.name }}, scheme: {{ $scheme }}}
            periodSeconds: 5
            failureThreshold: 36
          readinessProbe:
            httpGet: {path: /actuator/health/readiness, port: {{ $http.name }}, scheme: {{ $scheme }}}
            periodSeconds: 5
            failureThreshold: 3
          livenessProbe:
            httpGet: {path: /actuator/health/liveness, port: {{ $http.name }}, scheme: {{ $scheme }}}
            periodSeconds: 10
            failureThreshold: 3
          {{- else }}
          readinessProbe:
            httpGet: {path: /healthz, port: {{ $http.name }}}
            periodSeconds: 5
          livenessProbe:
            httpGet: {path: /healthz, port: {{ $http.name }}}
            periodSeconds: 10
          {{- end }}
          lifecycle:
            preStop:
              sleep: {seconds: {{ $v.preStopSeconds }}}
          resources:
            {{- toYaml $v.resources | nindent 12 }}
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities: {drop: [ALL]}
          volumeMounts:
            - {name: tmp, mountPath: /tmp}
            {{- if eq $v.runtime "spring" }}
            - {name: home, mountPath: /home/ubuntu}
            {{- end }}
            {{- if include "library.mtlsActive" . }}
            - {name: tls, mountPath: /etc/crypto-trading/tls, readOnly: true}
            {{- end }}
      volumes:
        # Read-only root file system: Tomcat / Netty / nginx write their temporary files here.
        - name: tmp
          emptyDir: {sizeLimit: 64Mi}
        {{- if eq $v.runtime "spring" }}
        # The Nacos client keeps its config snapshots (~/nacos, its fallback when Nacos is down) and its own log files
        # (~/logs/nacos) in the home directory of user 1000.
        - name: home
          emptyDir: {sizeLimit: 64Mi}
        {{- end }}
        {{- if include "library.mtlsActive" . }}
        # mTLS certificate (library.certificate). No subPath: the kubelet swaps the files when cert-manager renews it.
        - name: tls
          secret: {secretName: {{ include "library.name" $root }}-tls, defaultMode: 0440}
        {{- end }}
{{- end -}}
