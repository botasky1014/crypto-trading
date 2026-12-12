{{/* Automated sync of every child: prune what is no longer in Git, undo manual changes (self heal). */}}
{{- define "apps.syncPolicy" -}}
automated:
  prune: true
  selfHeal: true
syncOptions:
  - CreateNamespace=true
  - ServerSideApply=true
  {{- if .skipDryRunOnMissingResource }}
  # A CRD of the same wave (e.g. ServiceMonitor) may not exist yet: apply and retry instead of failing the dry run.
  - SkipDryRunOnMissingResource=true
  {{- end }}
retry:
  limit: 5
  backoff: {duration: 10s, factor: 2, maxDuration: 3m}
{{- end -}}

{{- define "apps.metadata" -}}
name: {{ .name }}
namespace: argocd
annotations:
  argocd.argoproj.io/sync-wave: {{ .wave | quote }}
labels:
  app.kubernetes.io/part-of: crypto-trading
finalizers:
  # Deleting the Application deletes what it deployed.
  - resources-finalizer.argocd.argoproj.io
{{- end -}}
