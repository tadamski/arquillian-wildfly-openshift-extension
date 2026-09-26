{{- define "wildfly-strict-proxy.name" -}}
{{- default .Values.deploymentName .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- define "wildfly-strict-proxy.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-proxy" .Values.deploymentName | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}

{{- define "wildfly-strict-proxy.namespace" -}}
{{- default .Release.Namespace .Values.namespace }}
{{- end }}
