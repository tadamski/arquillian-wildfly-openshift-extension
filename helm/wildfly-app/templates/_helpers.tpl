{{/*
Expand the name of the chart.
*/}}
{{- define "wildfly-app.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
Create a fully-qualified app name from the release name.
Truncated to 63 chars (Kubernetes DNS label limit).
The release name IS the application name — the proxy sub-chart and HAProxy
config both derive their names from it automatically.
*/}}
{{- define "wildfly-app.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}

{{/*
Namespace helper — uses the release namespace.
*/}}
{{- define "wildfly-app.namespace" -}}
{{- .Release.Namespace }}
{{- end }}

{{/*
Headless Service name.  Default: "<release-name>-headless".
Must match the headlessService value forwarded to wildfly-strict-proxy
(handled automatically via the wildfly-strict-proxy.headlessService helper).
*/}}
{{- define "wildfly-app.headlessServiceName" -}}
{{- if .Values.headlessService.nameOverride }}
{{- .Values.headlessService.nameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-headless" (include "wildfly-app.fullname" .) | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}

{{/*
ServiceAccount the pods run as.
  - deploy.serviceAccountName set      -> that account (chart does not create it)
  - else clustering.enabled            -> dedicated "<release>" account (chart creates it, see rbac.yaml)
  - else                               -> empty: field omitted, pod uses the namespace "default" SA
The clustering RoleBinding subject MUST be whatever this renders, so both read it from here.
*/}}
{{- define "wildfly-app.serviceAccountName" -}}
{{- if .Values.deploy.serviceAccountName -}}
{{- .Values.deploy.serviceAccountName -}}
{{- else if .Values.clustering.enabled -}}
{{- include "wildfly-app.fullname" . -}}
{{- end -}}
{{- end }}

{{/*
volumeClaimTemplate / volume name.  Default "<release>-volume" == the operator's "<name>-volume".
*/}}
{{- define "wildfly-app.storageClaimName" -}}
{{- default (printf "%s-volume" (include "wildfly-app.fullname" .)) .Values.deploy.storage.claimName -}}
{{- end }}

{{/*
Application image reference.
When image.tag is non-empty renders <repository>:<tag>.
When image.tag is empty (digest reference like repo@sha256:...) renders <repository> as-is.
*/}}
{{- define "wildfly-app.image" -}}
{{- if not .Values.image.repository }}
{{- fail "image.repository is required" }}
{{- end }}
{{- if .Values.image.tag }}
{{- printf "%s:%s" .Values.image.repository .Values.image.tag }}
{{- else }}
{{- .Values.image.repository }}
{{- end }}
{{- end }}

{{/*
imagePullSecrets block — rendered only when deploy.imagePullSecrets is set.
*/}}
{{- define "wildfly-app.imagePullSecrets" -}}
{{- if .Values.deploy.imagePullSecrets }}
imagePullSecrets:
{{- tpl (toYaml .Values.deploy.imagePullSecrets) . | nindent 2 }}
{{- end }}
{{- end }}

{{/*
Common selector labels — used by the StatefulSet, the Services, and the proxy
sub-chart's VAP policies (which match on the StatefulSet name).
*/}}
{{- define "wildfly-app.selectorLabels" -}}
app.kubernetes.io/name: {{ include "wildfly-app.fullname" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{/*
Full set of metadata labels (selector labels + chart version info).
*/}}
{{- define "wildfly-app.labels" -}}
{{ include "wildfly-app.selectorLabels" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{/*
wildfly-app.util.merge — merges an override template onto a base template.

Argument list: (list <context> "<override-template-name>" "<base-template-name>")
  [0]  top context (.Values, .Release, etc.)
  [1]  override template (destination) — wins on key conflicts
  [2]  base template (source) — provides defaults for missing keys

This intentionally mirrors wildfly-common.util.merge so the diff to the upstream
wildfly-charts PR is a rename:
  wildfly-app.util.merge  →  wildfly-common.util.merge

HOW HELM merge WORKS (important for the upstream PR rationale):
  merge $overrides $tpl  keeps [0]'s value when a key already exists in both.
  The OVERRIDE is argument [0] of merge (i.e. index . 1 of the input list).
  Therefore a child chart CAN override kind: Deployment → kind: StatefulSet by
  supplying a two-template call where [1] contains "kind: StatefulSet".
  That is exactly what the upstream PR does: workload.yaml passes either
  "wildfly.statefulset.overrides" or "wildfly.deployment.overrides" as [1].

NOTE on strategy vs updateStrategy:
  The base Deployment template sets spec.strategy: Recreate.
  A StatefulSet override must explicitly set spec.updateStrategy (different field
  name, different schema) AND omit spec.strategy — the merge does not remove keys,
  so if spec.strategy appears in the override it propagates.  The _statefulset.tpl
  base here never sets spec.strategy, so there is no bleed-through.
*/}}
{{- define "wildfly-app.util.merge" -}}
{{- $top       := first . -}}
{{- $overrides := fromYaml (include (index . 1) $top) | default (dict) -}}
{{- $tpl       := fromYaml (include (index . 2) $top) | default (dict) -}}
{{- toYaml (merge $overrides $tpl) -}}
{{- end -}}
