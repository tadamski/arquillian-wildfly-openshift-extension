# 02a — RESULT: How invariants are enforced without a controller

**Status:** complete  
**Blocks:** Phase B (tasks 03–07)  
**Prerequisite confirmed:** Gate 02 green (60 tests passing with static proxy)

---

## 1. Invariant enumeration

Source: `queue/README.md §5a` + full walk of
`/home/tomek/workspace/wildfly-operator/pkg/resources/` and `controllers/`.

### 1.1  Full invariant table

| # | Invariant | Source in operator | What breaks if violated | Loudness | Who can break it | Chosen mechanism | Residual risk |
|---|---|---|---|---|---|---|---|
| **I1** | `StatefulSet.spec.replicas ≤ MAX` | `checkStatefulSet()` enforces the WFS spec; the WFS spec itself is the ceiling | Pods beyond MAX have no HAProxy `use-server` rule; their affinity tokens produce 503 forever. Scale-down leaves orphaned PVCs. | **Silent** — pods run, traffic fails, no Kubernetes event | `kubectl scale`, HPA, GitOps drift | `ValidatingAdmissionPolicy` vap-replicas ✅ tested | Policy deletable by cluster-admin; HPA not covered (see §4) |
| **I2** | `jboss.node.name=$(POD_NAME)` injected into every WildFly pod | `injectNodeIdentity()` in `statefulsets.go` when `proxy.enabled=true` | Affinity token is wrong (defaults to literal `"1"` from cloud image). Every routed request gets 503 or misroutes silently — the worst B2 failure. | **Silent** — pods start, respond 200 on health, produce corrupt routing | Editing StatefulSet env vars, GitOps drift, upgrade that resets `JAVA_OPTS_APPEND` | Chart static template (values-driven) + `helm test` assertion | No admission block for env drift after install |
| **I3** | `jboss.tx.node.id=$(POD_NAME)` per pod | `injectNodeIdentity()` when `!deactivateTransactionRecovery` | XA recovery scans wrong node store; in-doubt transactions are not recovered or recovered on the wrong node | **Silent** (until a WFTXN000x error in app log hours/days later) | Same as I2 | Chart static template | Same drift gap as I2 |
| **I4** | Headless Service `clusterIP: None` and `publishNotReadyAddresses: false` | `newHeadlessService()` — ClusterIP None is set; pNA defaults to false | `publishNotReadyAddresses: true` routes to un-booted pods, producing false 200s from HAProxy before WildFly is ready. `clusterIP` change breaks per-pod DNS entirely. | **Silent until traffic arrives** | Direct Service edit, GitOps drift | Chart static template; headless clusterIP is immutable after creation | Service label-selector drift (active marker) not blocked |
| **I5** | Headless Service selector matches active-pod label (`wildfly.org/operated-by-headless=active`) | `newHeadlessService()` — selector includes the marker label | During scaledown, retiring pods receive DNS queries, prolonging incorrect routing | Operator-only concern: chart is one-shot, label never changes after install | (Operator-specific, not chart-relevant) | N/A — chart never changes pod labels post-install | — |
| **I6** | Proxy ConfigMap `haproxy.cfg` integrity — B2 directives (`retries 0`, no `redispatch`, `hold obsolete 0s`, `deny on srv_is_up`) | `configmap.go`:`CreateOrUpdateConfigMap()` re-renders and restores on every reconcile | Any softened directive enables silent misrouting; `option redispatch` is the single most dangerous edit | **Silent** — HAProxy runs normally, misroutes transactional requests | `kubectl edit configmap`, GitOps drift | `ValidatingAdmissionPolicy` vap-configmap ✅ tested | Policy allows service accounts (any SA can update from code); cluster-admin can delete policy |
| **I7** | Route/Ingress backend is `<name>-proxy` (not the app Service) | `routes/route.go`:`newRoute()` — targets proxy when `proxy.enabled=true` | Strict routing is bypassed entirely; traffic hits the ClusterIP LB, loses all stickiness guarantees | **Silent** | Creating/editing Route or Ingress | VAP vap-ingress ✅ tested (Ingress) — OpenShift Route not coverable by VAP | Route coverage gap: see §3.3 |
| **I8** | KUBE_PING RBAC: Role + RoleBinding granting `pods/endpoints` get/list/watch | `rbac/rbac.go`:`Reconcile()` — creates for `replicas > 1`, deletes for `replicas = 1` | JGroups KUBE_PING cannot discover cluster peers → singleton cluster, split-brain possible, EJB clustering breaks | **Logged** at WildFly startup (JGroups stack error), but the pod keeps running | Deleting Role or RoleBinding, RBAC controller drift | Chart static template (Phase B task 04) | No continuous enforcement; deletion goes undetected until restart |
| **I9** | `KUBERNETES_NAMESPACE` + `KUBERNETES_LABELS` env vars injected when `replicas > 1` | `envForClustering()` in `statefulset.go` | KUBE_PING falls back to non-Kubernetes discovery → cluster may not form | **Logged** (JGroups warning), non-fatal for single-replica | Env drift in StatefulSet | Chart static template (values-driven) | Env drift gap same as I2/I3 |
| **I10** | `STATEFULSET_HEADLESS_SERVICE_NAME` env var set to headless service name | `envForEJBRecovery()` | EJB recovery cannot resolve peer addresses via headless DNS | **Silent** until recovery is needed | Env drift in StatefulSet | Chart static template | Drift gap |
| **I11** | Storage layout: PVC per pod, mount at `$JBOSS_HOME/standalone/data` | `NewStatefulSet()` VolumeClaimTemplates | Per-pod TX logs on wrong path; file-store recovery breaks, data loss on restart | **Silent** until restart or recovery | VolumeClaimTemplate change (requires StatefulSet delete/recreate) | Chart static template; VCT is immutable after creation | Cannot change after creation without data loss |
| **I12** | Proxy Deployment labels `app.kubernetes.io/name=<name>-proxy` and `wildfly.org/component=strict-routing-proxy` | `proxy/proxy.go`:`LabelsForProxy()` | `CloudWildFlyContainer#waitForProxyReady` selector breaks; testsuite can't detect proxy readiness | Fails testsuite wait loop (detected) | Label editing on Deployment | Chart static template | — |
| **I13** | Recovery-aware scale-down coordination (pod drain before StatefulSet shrinks) | `transaction_recovery.go`:`processTransactionRecoveryScaleDown()` | In-flight XA transactions may be interrupted mid-commit; orphaned PREPARED records in transaction log | **Silent** data inconsistency | `kubectl scale` down, HPA scale-down, GitOps | **Not replaceable by VAP or chart** — requires active coordination logic | **This is the genuine gap** — see §5 |
| **I14** | Proxy idle timeout ≥ WildFly transaction timeout | `proxy.go`:`IdleTimeoutSeconds()` with annotation on Route | A long-running transaction is severed mid-flight by the proxy's TCP idle close | `WFTXN0037` in app log; transaction rolled back | Values edit post-install | Chart values (static); no drift detection | Customer misconfiguration of values |

---

## 2. ValidatingAdmissionPolicy evaluation

### 2.1  Platform availability

| Platform | Kubernetes version | VAP GA status |
|---|---|---|
| CRC (OpenShift 4.21.8) | 1.34.5 | ✅ GA (`admissionregistration.k8s.io/v1`) |
| OpenShift 4.12+ | 1.25+ (beta), 1.30+ (GA) | ✅ GA from OCP 4.17+ (k8s 1.30) |
| AKS | 1.30+ (generally available March 2024) | ✅ GA |
| EKS | 1.30+ (available August 2024) | ✅ GA |
| GKE | 1.30+ (available April 2024) | ✅ GA |

**Version floor:** Kubernetes 1.30 for GA. In beta (1.26–1.29) the API exists but must be explicitly enabled via a feature gate. **The cluster this was tested on is 1.34.5 — no flag needed.**

### 2.2  The hard caveat

Every `ValidatingAdmissionPolicy` in the chart is a Kubernetes object. A `cluster-admin` (or any principal with `delete` on `admissionregistration.k8s.io/validatingadmissionpolicies`) can delete it. This is unavoidable: admission infrastructure is itself administered at the cluster level. The policies are **defence-in-depth against accidental misconfigurations**, not a hard security boundary. The document says so in each policy's comment header — do not overclaim.

### 2.3  Policy 1 — `replicas > MAX` (vap-replicas)

**CEL:**
```
!(object.metadata.name == "<deployment>"
  && object.metadata.namespace == "<ns>")
|| !has(object.spec.replicas)
|| (object.spec.replicas <= int(variables.maxReplicas))
```

**CRC test results:**
- `patch replicas=11` on `service` StatefulSet → **REJECTED** ✅  
  `ValidatingAdmissionPolicy 'test-wildfly-replicas-ceiling' denied request: StatefulSet service replicas must not exceed 10`
- `patch replicas=5` on `service` StatefulSet → **allowed** ✅
- `patch replicas=11` on different-named StatefulSet → **allowed** ✅ (name guard works)

**Gap:** HPA bypass. HPA updates `scale` subresource directly; `ValidatingAdmissionPolicy` resource rule `UPDATE` on `statefulsets` does not intercept scale subresource updates. A deployed HPA can push replicas past MAX without triggering this policy. Mitigation: set `minReplicas`/`maxReplicas` in HPA to `≤ MAX`. This is a documentation requirement, not an enforceable one.

### 2.4  Policy 2 — proxy ConfigMap immutable (vap-configmap)

**CEL:**
```
!(object.metadata.name == "<deployment>-proxy-config"
  && object.metadata.namespace == "<ns>")
|| request.userInfo.username == <chartUser>
|| request.userInfo.username.startsWith("system:serviceaccount:")
|| request.userInfo.groups.exists(g, g == "system:masters")
|| request.userInfo.groups.exists(g, g == "cluster-admins")
```

**CRC test results:**
- `patch` by `developer` user → **REJECTED** ✅  
  `denied request: ConfigMap service-proxy-config is managed by the Helm chart`
- `patch` by `kubeadmin` (cluster-admin) → **allowed** ✅

**Gap:** The allowlist for service accounts is broad (`system:serviceaccount:*`). Any pod running as any SA can update the ConfigMap. Tightening to a specific SA (`system:serviceaccount:<ns>:<helm-sa>`) requires knowing the CI/CD identity at chart-install time — the `admissionPolicies.chartUser` value exists for this. The default is permissive; production deployments should narrow it.

**Gap:** OpenShift's `cluster-admins` group name varies across installations. The policy covers the two most common names; a customer on a different group name needs to add it to `chartUser` or widen the CEL.

### 2.5  Policy 3 — Ingress backend points at proxy (vap-ingress)

**CEL scope:** applies only to Ingresses labeled `wildfly.org/deployment: <deploymentName>`. Unlabeled Ingresses are not affected.

**CRC test results:**
- Ingress with `backend.service.name=service-loadbalancer` + label → **REJECTED** ✅
- Ingress with `backend.service.name=service-proxy` + label → **allowed** ✅
- Ingress without `wildfly.org/deployment` label → **allowed** ✅

**Hard gap — OpenShift Routes:** OpenShift uses `route.openshift.io/v1/Route`, not `networking.k8s.io/v1/Ingress`. VAP can match `Route` resources in its `resourceRules` but the CEL expression would need to handle the OpenShift-specific `.spec.to.name` path, not `.spec.rules[].http.paths[].backend.service.name`. This is expressible but requires OpenShift-specific VAP YAML that will fail on plain Kubernetes. Decision: **the chart should ship separate VAP files for Ingress (cross-platform) and Route (OpenShift-only), behind a `admissionPolicies.routeProtection` flag.** Not implemented in this task (Phase B scope).

---

## 3. Cheaper complements

### 3.1  `helm test` hook

A post-install test job can assert the deployed config matches expectations:
- `haproxy.cfg` contains `retries 0` and does not contain `redispatch`
- `StatefulSet` env section contains `JAVA_OPTS_APPEND` with `-Djboss.node.name=$(POD_NAME)`
- The proxy Service selector matches the Deployment labels

This catches drift **once at install time**, not continuously. It is a fast feedback loop for CI pipelines. It does not catch a user editing resources after install.

**Recommendation:** implement in task 05 (testsuite wiring) — a `helm test` job already fits naturally there.

### 3.2  Startup self-check (WildFly side)

A WildFly startup class (or a `pre-start` script in the S2I image) can read `jboss.node.name` and compare it to the pod name from `/etc/hostname`. If they differ, refuse to start.

**Problem:** this is application-layer code that must ship in `wildfly-cloud-galleon-pack` (the same boundary as the identity health endpoint). It is the right long-term answer but is blocked on the same prerequisite as the per-pod health check.

**Short-term substitute:** a `postStart` lifecycle hook in the chart that runs:
```sh
expected=$(cat /etc/hostname)
actual=$(java -cp /opt/jboss/wildfly/bin/client/jboss-cli-client.jar ... :read-attribute(name=server-state) 2>/dev/null || echo unknown)
```
This is fragile. The authoritative fix belongs in the Galleon layer.

### 3.3  Loud breach instead of impossible breach

Where admission cannot block (Route backend, env drift, HPA), make the failure **loud**:

- **Prometheus alert** on `haproxy_server_connection_errors_total > 0` where `server` matches a pod name not in `{0..MAX-1}` — fires when a token targets an unroutable ordinal. Requires Prometheus operator; alerts on consequence, not cause.
- **WildFly readiness failure** on wrong `jboss.node.name`: if the WildFly health endpoint could return `jboss.node.name` as a field, the chart's health probe could verify it. This is the Galleon-layer work again.
- **HAProxy logging**: `log stdout format raw local0 info` is already in the config; denials log at INFO. Piping proxy logs to an alert rule gives near-real-time detection of 503 storms caused by routing failures.

---

## 4. Residual risk — invariants nothing enforces

These are invariants where no available mechanism (VAP, helm test, static template) gives continuous or admission-time protection. The list, not the happy path, is what goes to the cloud team.

| Invariant | Gap | Consequence |
|---|---|---|
| **I13 — Recovery-aware scale-down** | Needs active coordination; a chart cannot do it. `kubectl scale` or HPA scale-down fires immediately, killing a pod mid-XA-commit. | In-doubt transactions, PREPARED records that must be manually recovered. This is the **largest single gap** in removing the operator. |
| **I2/I3 — Node identity env drift post-install** | VAP cannot block env edits to StatefulSet pod template (`spec.template.spec.containers[].env` is a generic update); CEL cannot validate arbitrary env var content. | Silent misrouting (I2) or XA recovery on wrong node (I3). Detectable only by helm test at next upgrade. |
| **I7 (Route) — Route backend bypass** | `route.openshift.io/v1/Route` requires OpenShift-specific VAP YAML not shipped in this task. | External traffic bypasses strict routing; B2 violated at the cluster edge. Customers see no error; transactions corrupt silently. |
| **I1 (HPA) — Scale-past-MAX via HPA subresource** | VAP `UPDATE` on `statefulsets` does not intercept the `scale` subresource. | Pods beyond MAX are unroutable; 503s for affected sessions. Loud in practice (503 storm) but not blocked at admission. |
| **I8 — KUBE_PING RBAC deletion** | Role/RoleBinding deletion is not catchable by VAP without a separate policy for `rbac.authorization.k8s.io`. Would need per-deployment policies watching Role/RoleBinding by name. | JGroups cluster does not form; EJB clustering breaks at next restart. Logged, not silent, but not blocked. |
| **I14 — Proxy timeout < TX timeout** | Values validation only at `helm install/upgrade`. No runtime enforcement. | Long transactions severed by TCP idle close; `WFTXN0037`. |

---

## 5. Recommendation

**Remove the operator — with the recovery-aware scale-down gap explicitly accepted in writing by the transaction team before Phase B begins.**

The operator's enforcement of invariants I1–I12 is replaceable at acceptable residual risk: VAP covers the three most dangerous silent failures (I1 replicas ceiling, I6 ConfigMap corruption, I7 Ingress bypass), and the remaining gaps (I2/I3 env drift, I8 RBAC deletion) produce either loud failures or are caught by the next `helm upgrade` cycle. The maintenance burden of the operator exceeds the protection value of these gaps.

The one genuinely irreplaceable function is **I13 — recovery-aware scale-down (transaction recovery coordination)**. The operator currently holds a pod alive until Narayana confirms all PREPARED records are committed or rolled back before the StatefulSet shrinks. Without it, `kubectl scale` or an HPA event can terminate a pod during an XA commit window, producing in-doubt transactions that require manual DBA intervention to resolve. The transaction team is building this capability independently (noted in README §1 item 2). **Phase B must not begin until either (a) the transaction team's recovery-aware scale-down ships, or (b) the cloud team formally accepts the risk that customers doing `kubectl scale` down will need to drain pods manually.** This is not a technical objection to the removal — it is a requirement to make the trade explicitly rather than silently.

Everything else is a documentation problem, not a platform problem.

---

## 6. Artifacts produced by this task

| Artifact | Location | Status |
|---|---|---|
| This document | `queue/02a-RESULT-enforcement-design.md` | ✅ |
| VAP: replicas ceiling (Helm template) | `helm/wildfly-strict-proxy/templates/vap-replicas.yaml` | ✅ CRC-tested |
| VAP: ConfigMap immutable (Helm template) | `helm/wildfly-strict-proxy/templates/vap-configmap.yaml` | ✅ CRC-tested |
| VAP: Ingress backend guard (Helm template) | `helm/wildfly-strict-proxy/templates/vap-ingress.yaml` | ✅ CRC-tested |
| VAP test inputs (standalone, no Helm) | `queue/vap-test-replicas.yaml`, `queue/vap-test-configmap.yaml`, `queue/vap-test-ingress.yaml` | ✅ CRC-tested |
| `values.yaml` addition: `admissionPolicies.*` | `helm/wildfly-strict-proxy/values.yaml` | ✅ |

VAPs are gated behind `admissionPolicies.enabled: false` by default. Set to `true` and configure `admissionPolicies.chartUser` to the identity that runs `helm install` before enabling in production.

---

## 7. Test log (CRC — Kubernetes 1.34.5 / OpenShift 4.21.8)

```
# Policy 1 — replicas ceiling
patch service replicas=11  →  REJECTED (VAP test-wildfly-replicas-ceiling)
patch service replicas=5   →  allowed
patch vap-test-dummy replicas=11 → allowed (name guard)

# Policy 2 — ConfigMap immutable
patch service-proxy-config as developer  →  REJECTED (VAP test-wildfly-configmap-immutable)
patch service-proxy-config as kubeadmin  →  allowed

# Policy 3 — Ingress backend
Ingress backend=service-loadbalancer + label  →  REJECTED (VAP test-wildfly-ingress-backend)
Ingress backend=service-proxy + label         →  allowed
Ingress without wildfly.org/deployment label  →  allowed
```

CEL iterations during testing:
1. `object.spec.replicas == null` → `!has(object.spec.replicas)` (CEL null-check is `has()`)
2. `request.userInfo.groups != null &&` guard → removed (groups is always a list in Kubernetes 1.30+)
3. `object.metadata.labels.exists()` → `has(object.metadata.labels) && object.metadata.labels.exists()` (labels map may be nil)
4. `object.spec.defaultBackend == null` → `!has(object.spec.defaultBackend)` (optional field)
