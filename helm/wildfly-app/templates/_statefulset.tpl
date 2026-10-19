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
      {{- /* Only set when clustering.enabled or deploy.serviceAccountName is given;
             otherwise the pod runs as the namespace "default" SA and no SA is rendered. */}}
      {{- with (include "wildfly-app.serviceAccountName" .) }}
      serviceAccountName: {{ . }}
      {{- end }}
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
            {{- if .Values.clustering.enabled }}
            - name: ping
              containerPort: 8888
              protocol: TCP
            {{- end }}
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
            {{- if .Values.clustering.enabled }}
            # POD_IP — JGroups binds its private interface to the pod IP.  The image default
            # (jboss.bind.address.private=127.0.0.1) makes peers unreachable even when
            # KUBE_PING lists them.  Must be defined BEFORE JAVA_OPTS_APPEND references it.
            - name: POD_IP
              valueFrom:
                fieldRef:
                  fieldPath: status.podIP
            {{- end }}
            # jboss.tx.node.id — operator parity (injectNodeIdentity setTxNodeID).
            # The image ships node-identifier="${jboss.tx.node.id:1}", i.e. the same
            # non-unique "1" on every pod; XA recovery needs a unique, restart-stable
            # id per pod.  Set whenever recovery is active.
            - name: JAVA_OPTS_APPEND
              value: >-
                -Djboss.node.name=$(POD_NAME)
                {{- if not .Values.deploy.deactivateTransactionRecovery }} -Djboss.tx.node.id=$(POD_NAME){{- end }}
                {{- if .Values.clustering.enabled }} -Djboss.bind.address.private=$(POD_IP){{- end }}
                {{- if .Values.deploy.javaOptsAppend }} {{ .Values.deploy.javaOptsAppend }}{{- end }}
            # Operator parity (envForEJBRecovery): headless Service used by EJB recovery.
            - name: STATEFULSET_HEADLESS_SERVICE_NAME
              value: {{ include "wildfly-app.headlessServiceName" . | quote }}
            {{- if .Values.clustering.enabled }}
            # Cloud cluster discovery: JGroups KUBE_PING protocol.
            # Gated on clustering.enabled, NOT on replicas (see values.yaml).
            - name: KUBERNETES_NAMESPACE
              valueFrom:
                fieldRef:
                  apiVersion: v1
                  fieldPath: metadata.namespace
            - name: KUBERNETES_LABELS
              value: {{ printf "app.kubernetes.io/name=%s,app.kubernetes.io/instance=%s" (include "wildfly-app.fullname" .) .Release.Name | quote }}
            # Boot hook that configures KUBE_PING (see clustering-configmap.yaml).
            - name: CLI_LAUNCH_SCRIPT
              value: /etc/wildfly-clustering/kube-ping.cli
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
          {{- if or .Values.deploy.storage.enabled .Values.clustering.enabled .Values.deploy.configMaps }}
          volumeMounts:
            {{- if .Values.deploy.storage.enabled }}
            - name: {{ include "wildfly-app.storageClaimName" . }}
              mountPath: /opt/server/standalone/data
            {{- end }}
            {{- if .Values.clustering.enabled }}
            - name: clustering-cli
              mountPath: /etc/wildfly-clustering
              readOnly: true
            {{- end }}
            {{- /* CR parity: spec.configMaps -> /etc/configmaps/<name> */}}
            {{- range .Values.deploy.configMaps }}
            - name: configmap-{{ . }}
              mountPath: /etc/configmaps/{{ . }}
              readOnly: true
            {{- end }}
          {{- end }}
      {{- if or .Values.clustering.enabled .Values.deploy.configMaps }}
      volumes:
        {{- if .Values.clustering.enabled }}
        - name: clustering-cli
          configMap:
            name: {{ include "wildfly-app.fullname" . }}-clustering-cli
        {{- end }}
        {{- range .Values.deploy.configMaps }}
        - name: configmap-{{ . }}
          configMap:
            name: {{ . }}
        {{- end }}
      {{- end }}
  {{- if .Values.deploy.storage.enabled }}
  # ---------------------------------------------------------------------------
  # volumeClaimTemplates — CR parity: spec.storage.volumeClaimTemplate
  # Each pod receives its own PVC: <claimName>-<release>-<N>
  # Omitted entirely when deploy.storage.enabled is false (EmptyDir / CI use).
  # ---------------------------------------------------------------------------
  volumeClaimTemplates:
    - metadata:
        name: {{ include "wildfly-app.storageClaimName" . }}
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

