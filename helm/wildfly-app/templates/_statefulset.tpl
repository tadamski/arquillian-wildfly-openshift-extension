{{/*
wildfly-app.statefulset.tpl — base StatefulSet template.

This mirrors the shape of wildfly-common._deployment.yaml so the diff to the
upstream wildfly-charts PR is minimal:
  - wildfly-common gets a _statefulset.yaml with this content
  - charts/wildfly/templates/workload.yaml delegates here when deploy.kind=StatefulSet

Call via wildfly-app.util.merge (see _helpers.tpl), not directly:
  {{- include "wildfly-app.util.merge" (list . "wildfly-app.statefulset.overrides" "wildfly-app.statefulset.tpl") -}}
*/}}
{{- define "wildfly-app.statefulset.tpl" -}}
apiVersion: apps/v1
kind: StatefulSet
metadata:
  name: {{ include "wildfly-app.fullname" . }}
  namespace: {{ include "wildfly-app.namespace" . }}
  labels:
    {{- include "wildfly-app.labels" . | nindent 4 }}
spec:
  # serviceName must reference the headless Service so each pod gets a stable
  # DNS entry: <release>-<N>.<headless>.<ns>.svc.<domain>
  # This is the foundation of the entire strict-routing scheme — do not remove.
  serviceName: {{ include "wildfly-app.headlessServiceName" . }}
  replicas: {{ .Values.deploy.replicas }}
  podManagementPolicy: {{ .Values.deploy.podManagementPolicy }}
  updateStrategy:
    {{- toYaml .Values.deploy.updateStrategy | nindent 4 }}
  selector:
    matchLabels:
      {{- include "wildfly-app.selectorLabels" . | nindent 6 }}
  template:
    metadata:
      labels:
        {{- include "wildfly-app.selectorLabels" . | nindent 8 }}
      {{- with .Values.deploy.podAnnotations }}
      annotations:
        {{- toYaml . | nindent 8 }}
      {{- end }}
    spec:
      serviceAccountName: {{ default "default" .Values.deploy.serviceAccountName }}
      {{- include "wildfly-app.imagePullSecrets" . | nindent 6 -}}
      containers:
        - name: {{ include "wildfly-app.fullname" . }}
          image: {{ include "wildfly-app.image" . }}
          imagePullPolicy: {{ .Values.image.pullPolicy }}
          ports:
            - name: http
              containerPort: 8080
              protocol: TCP
            - name: admin
              containerPort: 9990
              protocol: TCP
            - name: ping
              containerPort: 8888
              protocol: TCP
          {{- if .Values.deploy.resources }}
          resources:
            {{- toYaml .Values.deploy.resources | nindent 12 }}
          {{- end }}
          {{- if .Values.deploy.livenessProbe }}
          livenessProbe:
            {{- tpl (toYaml .Values.deploy.livenessProbe) . | nindent 12 }}
          {{- end }}
          {{- if .Values.deploy.readinessProbe }}
          readinessProbe:
            {{- tpl (toYaml .Values.deploy.readinessProbe) . | nindent 12 }}
          {{- end }}
          {{- if .Values.deploy.startupProbe }}
          startupProbe:
            {{- tpl (toYaml .Values.deploy.startupProbe) . | nindent 12 }}
          {{- end }}
          {{- if .Values.deploy.securityContext }}
          securityContext:
            {{- toYaml .Values.deploy.securityContext | nindent 12 }}
          {{- end }}
          env:
            # ----------------------------------------------------------------
            # POD_NAME — downward API.
            # INVARIANT: this env var MUST be present and sourced from
            # metadata.name.  The affinity token the proxy sets equals this
            # value; removing or reassigning it breaks strict routing silently.
            # Enforced at admission time by the vap-env-drift policy.
            # ----------------------------------------------------------------
            - name: POD_NAME
              valueFrom:
                fieldRef:
                  fieldPath: metadata.name
            # ----------------------------------------------------------------
            # jboss.node.name injection — first-class chart responsibility.
            # The operator injected this only when proxy.enabled: true.
            # The chart injects it unconditionally: StatefulSet routing and XA
            # recovery both depend on stable, pod-name-equal node identity
            # regardless of whether a proxy is in front.
            # INVARIANT: JAVA_OPTS_APPEND must contain
            # -Djboss.node.name=$(POD_NAME).  Enforced by vap-env-drift.
            # ----------------------------------------------------------------
            - name: JAVA_OPTS_APPEND
              value: >-
                -Djboss.node.name=$(POD_NAME)
                {{- if .Values.deploy.javaOptsAppend }} {{ .Values.deploy.javaOptsAppend }}{{- end }}
            {{- if gt (int .Values.deploy.replicas) 1 }}
            # Cloud cluster discovery: JGroups KUBE_PING protocol
            - name: KUBERNETES_NAMESPACE
              valueFrom:
                fieldRef:
                  apiVersion: v1
                  fieldPath: metadata.namespace
            - name: KUBERNETES_LABELS
              value: {{ printf "app.kubernetes.io/name=%s,app.kubernetes.io/instance=%s" (include "wildfly-app.fullname" .) .Release.Name | quote }}
            {{- end }}
            - name: ENABLE_GENERATE_DEFAULT_DATASOURCE
              value: "false"
            {{- if .Values.deploy.deactivateTransactionRecovery }}
            # CR parity: spec.deactivateTransactionRecovery
            - name: RECOVER
              value: "false"
            {{- end }}
            {{- if .Values.deploy.env }}
            {{- tpl (toYaml .Values.deploy.env) . | nindent 12 }}
            {{- end }}
          {{- if .Values.deploy.envFrom }}
          envFrom:
            {{- tpl (toYaml .Values.deploy.envFrom) . | nindent 12 }}
          {{- end }}
          {{- if .Values.deploy.storage.enabled }}
          volumeMounts:
            - name: {{ .Values.deploy.storage.claimName }}
              mountPath: /opt/server/standalone/data
          {{- end }}
  {{- if .Values.deploy.storage.enabled }}
  # ---------------------------------------------------------------------------
  # volumeClaimTemplates — CR parity: spec.storage.volumeClaimTemplate
  # Each pod receives its own PVC: <claimName>-<release>-<N>
  # Omitted entirely when deploy.storage.enabled is false (EmptyDir / CI use).
  # ---------------------------------------------------------------------------
  volumeClaimTemplates:
    - metadata:
        name: {{ .Values.deploy.storage.claimName }}
      spec:
        accessModes:
          {{- toYaml .Values.deploy.storage.accessModes | nindent 10 }}
        resources:
          {{- toYaml .Values.deploy.storage.resources | nindent 10 }}
        {{- if .Values.deploy.storage.storageClassName }}
        storageClassName: {{ .Values.deploy.storage.storageClassName }}
        {{- end }}
  {{- end }}
{{- end -}}

{{/*
wildfly-app.statefulset — public entry point.
Applies the user-supplied override template on top of the base via util.merge,
exactly as wildfly-common.deployment works.
*/}}
{{- define "wildfly-app.statefulset" -}}
{{- include "wildfly-app.util.merge" (append . "wildfly-app.statefulset.tpl") -}}
{{- end -}}
{{/*
wildfly-app.workload.overrides — per-chart customisation hook (empty).
This is the override template passed as argument [1] to wildfly-app.util.merge
in workload.yaml.  It is intentionally empty: all customisation is done through
values.yaml.  In the upstream PR the equivalent is the wildfly.statefulset
override template in charts/wildfly/templates/deployment.yaml.
*/}}
{{- define "wildfly-app.workload.overrides" -}}
{{- end -}}

