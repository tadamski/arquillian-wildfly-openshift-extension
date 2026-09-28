{{/*
deploymentName defaults to .Release.Name when the value is empty.
This allows the chart to be used as a sub-chart dependency of wildfly-app
without requiring an explicit --set: the release name of the PARENT chart
is propagated as .Release.Name in the sub-chart context.
*/}}
{{- define "wildfly-strict-proxy.deploymentName" -}}
{{- coalesce .Values.deploymentName .Release.Name | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- define "wildfly-strict-proxy.name" -}}
{{- default (include "wildfly-strict-proxy.deploymentName" .) .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- define "wildfly-strict-proxy.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-proxy" (include "wildfly-strict-proxy.deploymentName" .) | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}

{{/*
headlessService defaults to "<deploymentName>-headless" when empty.
Must match wildfly-app's headlessServiceName helper.
*/}}
{{- define "wildfly-strict-proxy.headlessService" -}}
{{- if .Values.headlessService }}
{{- .Values.headlessService }}
{{- else }}
{{- printf "%s-headless" (include "wildfly-strict-proxy.deploymentName" .) | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}

{{- define "wildfly-strict-proxy.namespace" -}}
{{- default .Release.Namespace .Values.namespace }}
{{- end }}
