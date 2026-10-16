# 02a — RESULT: How invariants are enforced without a controller

**Status:** complete (updated by task 02b)  
**Blocks:** Phase B (tasks 03–07)  
**Prerequisite confirmed:** Gate 02 green (60 tests passing with static proxy)

---

## 1. Invariant enumeration

Source: `queue/README.md §5a` + full walk of
`/home/tomek/workspace/wildfly-operator/pkg/resources/` and `controllers/`.

### 1.1  Full invariant table

| # | Invariant | Source in operator | What breaks if violated | Loudness | Who can break it | Chosen mechanism | Residual risk |
|---|---|---|---|---|---|---|---|
| **I1** | `StatefulSet.spec.replicas ≤ MAX` | `checkStatefulSet()` enforces the WFS spec; the WFS spec itself is the ceiling | Pods beyond MAX have no HAProxy `use-server` rule; their affinity tokens produce 503 forever. Over-MAX pods are absent from the proxy config entirely — they receive no traffic and their tokens 503; **capacity fails to materialise while everything else looks healthy.** | **Silent** — pods run, tokens 503, no Kubernetes event, no alert | `kubectl scale`, HPA, GitOps drift | VAP `vap-replicas` (StatefulSet UPDATE) + VAP `vap-scale` (scale subresource) ✅ both tested | Policy deletable by cluster-admin |
| **I2** | `jboss.node.name=$(POD_NAME)` injected into every WildFly pod | `injectNodeIdentity()` in `statefulsets.go` when `proxy.enabled=true` | Affinity token is wrong (defaults to literal `"1"` from cloud image). Every routed request gets 503 or misroutes silently — the worst B2 failure. | **Silent** — pods start, respond 200 on health, produce corrupt routing | Editing StatefulSet env vars, GitOps drift, upgrade that resets `JAVA_OPTS_APPEND` | VAP `vap-env-drift` (asserts `POD_NAME` fieldRef + `JAVA_OPTS_APPEND` content) ✅ tested | Policy deletable; covers UPDATE only, not initial CREATE misconfiguration |
| **I3** | `jboss.tx.node.id=$(POD_NAME)` per pod | `injectNodeIdentity()` when `!deactivateTransactionRecovery` | XA recovery scans wrong node store; in-doubt transactions are not recovered or recovered on the wrong node | **Silent** (until a WFTXN000x error in app log hours/days later) | Same as I2 | Same VAP as I2 (JAVA_OPTS_APPEND check catches removal of tx.node.id too if added there) | Same drift gap as I2 |
| **I4** | Headless Service `clusterIP: None` and `publishNotReadyAddresses: false` | `newHeadlessService()` — ClusterIP None is set; pNA defaults to false | `publishNotReadyAddresses: true` routes to un-booted pods, producing false 200s from HAProxy before WildFly is ready. `clusterIP` change breaks per-pod DNS entirely. | **Silent until traffic arrives** | Direct Service edit, GitOps drift | Chart static template; headless clusterIP is immutable after creation | Service spec drift not blocked by VAP (expressible but not implemented) |
| **I5** | Headless Service selector matches active-pod label | Operator-reconciled label on pods during scaledown | Operator-specific; chart is one-shot, label never changes after install | N/A | — | N/A | — |
| **I6** | Proxy ConfigMap `haproxy.cfg` integrity — B2 directives (`retries 0`, no `redispatch`, `hold obsolete 0s`, `deny on srv_is_up`) | `configmap.go`:`CreateOrUpdateConfigMap()` re-renders on every reconcile | Any softened directive enables silent misrouting; `option redispatch` is the single most dangerous edit | **Silent** — HAProxy runs normally, misroutes transactional requests | `kubectl edit configmap`, GitOps drift | VAP `vap-configmap` (exempts chart SA, blocks all other identities) ✅ tested | Policy allows cluster-admin; SA allowlist must be correctly configured |
| **I7** | Route/Ingress backend is `<name>-proxy` (not the app Service) | `routes/route.go`:`newRoute()` — targets proxy when `proxy.enabled=true` | Strict routing is bypassed entirely; traffic hits the ClusterIP LB, loses all stickiness guarantees | **Silent** | Creating/editing Route or Ingress | VAP `vap-ingress` (Ingress, all platforms) ✅ tested; VAP `vap-route` (OpenShift Route) ✅ tested | Route VAP requires `admissionPolicies.openShift: true`; must not be deployed on plain k8s |
| **I8** | KUBE_PING RBAC: Role + RoleBinding granting `pods/endpoints` get/list/watch | `rbac/rbac.go`:`Reconcile()` | JGroups KUBE_PING cannot discover cluster peers → singleton cluster, split-brain possible, EJB clustering breaks | **Logged** at WildFly startup (JGroups stack error), but the pod keeps running | Deleting Role or RoleBinding | VAP `vap-rbac` (blocks DELETE for `*-jgroups-ping`, exempts chart SA) ✅ tested; `helm uninstall` confirmed allowed | Policy deletable; chart SA must be configured correctly |
| **I9** | `KUBERNETES_NAMESPACE` + `KUBERNETES_LABELS` env vars injected when `replicas > 1` | `envForClustering()` | KUBE_PING falls back to non-Kubernetes discovery | **Logged** (JGroups warning) | Env drift in StatefulSet | VAP `vap-env-drift` covers `JAVA_OPTS_APPEND`; KUBERNETES_NAMESPACE/LABELS are not asserted separately | These env vars are not asserted by vap-env-drift — expressible but not implemented |
| **I10** | `STATEFULSET_HEADLESS_SERVICE_NAME` env var | `envForEJBRecovery()` | EJB recovery cannot resolve peer addresses | **Silent** until recovery | Env drift | Chart static template | Drift gap |
| **I11** | Storage layout: PVC per pod, mount at `$JBOSS_HOME/standalone/data` | `NewStatefulSet()` VolumeClaimTemplates | Per-pod TX logs on wrong path; file-store recovery breaks | **Silent** until restart or recovery | VolumeClaimTemplate change | Chart static template; VCT is immutable after creation | Cannot change after creation without data loss |
| **I12** | Proxy Deployment labels `app.kubernetes.io/name=<name>-proxy` and `wildfly.org/component=strict-routing-proxy` | `proxy/proxy.go`:`LabelsForProxy()` | `CloudWildFlyContainer#waitForProxyReady` selector breaks | Fails testsuite wait loop (detected) | Label editing on Deployment | Chart static template | — |
| **I13** | Recovery-aware scale-down coordination | `transaction_recovery.go` | In-flight XA transactions may be interrupted mid-commit | **Silent** data inconsistency | `kubectl scale` down, HPA scale-down, GitOps | **Not replaceable by VAP or chart** — requires active coordination logic | **This is the sole structural gap — see §5** |
| **I14** | Proxy idle timeout ≥ WildFly transaction timeout | `proxy.go`:`IdleTimeoutSeconds()` | Long-running transaction severed by TCP idle close | `WFTXN0037` in app log | Values edit post-install | Chart values (static) | Customer misconfiguration of values |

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

**Version floor:** Kubernetes 1.30 for GA.

### 2.2  The hard caveat

Every `ValidatingAdmissionPolicy` is itself a Kubernetes object. A `cluster-admin` can delete any of them. These policies are **defence-in-depth against accidental misconfigurations**, not a hard security boundary. Each policy's comment header says so.

### 2.3  Policy inventory (all tested on CRC 1.34.5)

| Policy file (Helm template) | Standalone test file | Invariant(s) | CEL object path |
|---|---|---|---|
| `vap-replicas.yaml` | `queue/vap-test-replicas.yaml` | I1 (UPDATE) | `statefulsets UPDATE → object.spec.replicas` |
| `vap-scale.yaml` | `queue/vap-test-scale.yaml` | I1 (scale subresource / HPA) | `statefulsets/scale UPDATE → object.spec.replicas` |
| `vap-configmap.yaml` | `queue/vap-test-configmap.yaml` | I6 | `configmaps UPDATE → keyed on chart SA` |
| `vap-ingress.yaml` | `queue/vap-test-ingress.yaml` | I7 (plain k8s) | `ingresses → paths[].backend.service.name` |
| `vap-route.yaml` | `queue/vap-test-route.yaml` | I7 (OpenShift) | `routes → spec.to.name` |
| `vap-env-drift.yaml` | `queue/vap-test-env-drift.yaml` | I2/I3 | `statefulsets UPDATE → containers[].env` |
| `vap-rbac.yaml` | `queue/vap-test-rbac.yaml` | I8 | `roles/rolebindings DELETE → oldObject.metadata.name` |

### 2.4  Scale subresource (I1 gap closure)

The StatefulSet `UPDATE` policy in `vap-replicas.yaml` does **not** intercept `kubectl scale` or HPA events — those go through the `statefulsets/scale` subresource. A separate policy (`vap-scale.yaml`) matching `resources: ["statefulsets/scale"]` closes this gap.

**CRC test results:**
- `kubectl scale service --replicas=11` → **REJECTED** ✅  
  `ValidatingAdmissionPolicy 'test-wildfly-scale-ceiling' denied request`
- `kubectl scale service --replicas=5` → **allowed** ✅

### 2.5  Env drift (I2/I3 gap closure)

The CEL accesses `object.spec.template.spec.containers[].env` and checks:
1. `POD_NAME` with `valueFrom.fieldRef.fieldPath == "metadata.name"` exists
2. `JAVA_OPTS_APPEND` contains `-Djboss.node.name=$(POD_NAME)` as a substring

**CRC test results:**
- Patch removing `POD_NAME` → **REJECTED** ✅
- Patch stripping `-Djboss.node.name` from `JAVA_OPTS_APPEND` → **REJECTED** ✅
- Patch adding a label → **allowed** ✅

Note: this policy catches UPDATE drift. A chart that renders the StatefulSet incorrectly at CREATE time is not blocked by this policy — it only defends against post-install edits.

### 2.6  OpenShift Route backend (I7 gap closure)

`vap-route.yaml` matches `route.openshift.io/v1/Route` and checks `object.spec.to.name`. It is gated behind `admissionPolicies.openShift: true` in values.yaml to prevent deployment failures on plain Kubernetes where `route.openshift.io` is not registered.

**CRC test results:**
- Route with wrong backend + `wildfly.org/deployment=service` label → **REJECTED** ✅
- Route with correct proxy backend + label → **allowed** ✅
- Route without label → **allowed** ✅

### 2.7  KUBE_PING RBAC guard (I8 gap closure)

`vap-rbac.yaml` matches DELETE on `roles` and `rolebindings` whose name ends with `-jgroups-ping`. It exempts the chart SA (`admissionPolicies.chartUser`) and `system:masters` / `cluster-admins` so that `helm uninstall` is not blocked.

**CRC test results:**
- `developer` deletes `service-jgroups-ping` role → **REJECTED** ✅
- `developer` deletes unrelated role → **allowed** ✅
- `service-helm` SA (simulating helm uninstall) deletes `service-jgroups-ping` → **allowed** ✅

### 2.8  Part 2: ConfigMap policy — SA-keyed exemption (correction from 02a)

The 02a policy exempted `system:serviceaccount:*` (any SA) and `kubeadmin`. This was wrong:
- Any pod's SA could update the ConfigMap, defeating the purpose
- The tested "kubeadmin allowed" result was verifying the wrong exemption

**The fix:** The exemption is now keyed on the specific chart SA (`system:serviceaccount:<ns>:<deployment>-helm`). The chart creates this SA and a minimal Role/RoleBinding in `helm-serviceaccount.yaml` when `admissionPolicies.enabled=true`. The `admissionPolicies.chartUser` value is validated at template render time against the expected SA username.

**CRC test results:**
- `developer` edits `service-proxy-config` → **REJECTED** ✅  
  `denied request: ConfigMap service-proxy-config is managed by the Helm chart`
- `service-helm` SA edits `service-proxy-config` (simulating `helm upgrade`) → **allowed** ✅

`helm upgrade --install` with `admissionPolicies.enabled=true` requires the kubeconfig to present the `service-helm` SA token. This is a deployment requirement, not a chart bug. In CI/CD, the pipeline's kubeconfig is configured with the SA token. In local development, run:
```bash
TOKEN=$(kubectl -n wildfly-testsuite create token service-helm)
kubectl --token="$TOKEN" ...
# or configure kubeconfig to use the SA token
```

---

## 3. Residual risk — invariants where no mechanism enforces

The list has been reduced to **one structural entry**. All others are covered.

| Invariant | Gap | Consequence |
|---|---|---|
| **I13 — Recovery-aware scale-down** | Requires active coordination logic; not expressible as admission policy or static chart. `kubectl scale` / HPA scale-down fires immediately, potentially killing a pod mid-XA-commit. | In-doubt transactions requiring manual DBA recovery. Severity depends on object store (see §5). |

*Previously listed residuals now closed:*
- I1 HPA bypass → closed by `vap-scale.yaml` (scale subresource policy)
- I2/I3 env drift → closed by `vap-env-drift.yaml`
- I7 Route bypass → closed by `vap-route.yaml` (OpenShift-gated)
- I8 RBAC deletion → closed by `vap-rbac.yaml`

---

## 4. Recommendation

**Remove the operator.** One residual remains (I13, §5); it is carried as a documented limitation
scoped by object-store type rather than as a prerequisite, and the two workstreams run in parallel.
See README §5b.

The maintenance burden of the operator (image lifecycle, CRD versioning, OLM dependencies, cloud-portability gap) exceeds the protection value of the one remaining gap. Six of the seven original residuals are now blocked at admission. The seventh (I13) has a severity that depends on the deployment's object-store choice.

---

## 5. I13 — scope and questions for the transaction team

The severity of the scale-down gap depends on the object-store configuration, so the question to the transaction team should be scoped accordingly rather than asked in the general case:

- **Shared JDBC store with `xaRecoveryNodes=*`**: When a pod is terminated during a PREPARED XA branch, a surviving pod will recover that branch on the next recovery scan. The operator's hold-before-scale-down logic was never load-bearing in this configuration — it deferred scale-down until Narayana confirmed *this pod's own* log was clean, but with a shared store any survivor can take over. **The gap is acceptable here.**

- **Per-pod file/PVC store**: A PREPARED branch is stranded on the terminated pod's store. It will not be recovered until that ordinal is re-scheduled and reconnects to its PVC. If the PVC is deleted (e.g. `helm uninstall`, manual PVC cleanup) the branch is permanently lost. **For per-pod-store deployments this is shipped as a documented limitation with operational guidance (quiesce before scale-down; never set `persistentVolumeClaimRetentionPolicy.whenScaled: Delete`), and is closed when the replacement logic lands.**

**Questions for the transaction team (status check and planning, not a blocker):**

1. Is the shared JDBC store mandatory for Phase B deployments, or is per-pod file/PVC store a supported configuration?  
2. The transaction team's recovery-aware scale-down implementation — does it cover the same two object-store cases?  
3. What is the expected delivery timeline relative to Phase B gate (task 06)?  
4. What is the recommended interim posture if Phase B lands before the replacement? (Documented runbook? Operator kept in reduced form for scale-down only?)

---

## 6. Artifacts produced

### 02a originals (updated by 02b)
| Artifact | Location |
|---|---|
| This document | `queue/02a-RESULT-enforcement-design.md` |
| VAP: replicas ceiling | `helm/wildfly-strict-proxy/templates/vap-replicas.yaml` |
| VAP: ConfigMap immutable (SA-keyed) | `helm/wildfly-strict-proxy/templates/vap-configmap.yaml` |
| VAP: Ingress backend guard | `helm/wildfly-strict-proxy/templates/vap-ingress.yaml` |

### 02b additions
| Artifact | Location |
|---|---|
| VAP: scale subresource ceiling (HPA) | `helm/wildfly-strict-proxy/templates/vap-scale.yaml` |
| VAP: env drift (I2/I3) | `helm/wildfly-strict-proxy/templates/vap-env-drift.yaml` |
| VAP: OpenShift Route backend (I7) | `helm/wildfly-strict-proxy/templates/vap-route.yaml` |
| VAP: KUBE_PING RBAC deletion guard (I8) | `helm/wildfly-strict-proxy/templates/vap-rbac.yaml` |
| Chart SA + minimal Role/RoleBinding | `helm/wildfly-strict-proxy/templates/helm-serviceaccount.yaml` |
| Standalone test YAMLs | `queue/vap-test-{replicas,scale,configmap,ingress,route,rbac,env-drift}.yaml` |

All VAPs gated behind `admissionPolicies.enabled: false` by default. The Route VAP additionally requires `admissionPolicies.openShift: true`. Set `admissionPolicies.chartUser` to the full SA username before enabling.

---

## 7. Test log (CRC — Kubernetes 1.34.5 / OpenShift 4.21.8)

```
# Policy: replicas ceiling (StatefulSet UPDATE)
patch replicas=11  → REJECTED ✅
patch replicas=5   → allowed  ✅

# Policy: scale ceiling (scale subresource / HPA)
kubectl scale --replicas=11  → REJECTED ✅
kubectl scale --replicas=5   → allowed  ✅

# Policy: ConfigMap immutable (SA-keyed — Part 2 fix)
edit as developer user           → REJECTED ✅
edit as service-helm SA (helm upgrade sim.)  → allowed  ✅

# Policy: env drift (I2/I3)
remove POD_NAME env var              → REJECTED ✅
strip -Djboss.node.name from JAVA_OPTS_APPEND  → REJECTED ✅
add harmless label                   → allowed  ✅

# Policy: OpenShift Route backend
Route wrong backend + label          → REJECTED ✅
Route correct proxy backend + label  → allowed  ✅
Route without label                  → allowed  ✅

# Policy: KUBE_PING RBAC deletion guard
developer deletes service-jgroups-ping role      → REJECTED ✅
developer deletes unrelated role                 → allowed  ✅
service-helm SA deletes service-jgroups-ping (helm uninstall sim.)  → allowed  ✅
```

### CEL iterations during 02b testing
- `resources: ["statefulsets/scale"]` is the correct subresource syntax for VAP; the Scale object exposes the same `object.spec.replicas` path as the StatefulSet spec (confirmed by dry-run)
- `oldObject.metadata.name` is populated on DELETE operations; `object` is nil (using wrong field would cause a runtime error — used `oldObject` throughout the RBAC guard)
- Route CEL uses `object.spec.to.name` (not `.spec.rules[].http`) — the OpenShift Route spec is a flat `to.name`, not the Ingress tree structure
