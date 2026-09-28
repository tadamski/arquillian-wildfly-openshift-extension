# 02c — RESULT: Policies under a real install

**Status:** complete  
**Input:** `02a`/`02b` VAP policies, Helm chart `helm/wildfly-strict-proxy/`  
**CRC cluster:** Kubernetes 1.34.5 / OpenShift 4.21.8

---

## 1. Real helm round-trip as `developer`

### 1a. Round-trip with `admissionPolicies.enabled=false` (the default)

```
helm upgrade --install <release> helm/wildfly-strict-proxy \
  --set deploymentName=test02c \
  --namespace wildfly-testsuite
```

Result as `developer` user:

| Operation | Result |
|---|---|
| `helm upgrade --install` (first install) | ✅ succeeded |
| `helm upgrade --install` (upgrade, changed maxReplicas) | ✅ succeeded |
| `helm uninstall` | ✅ succeeded |

**The normal testsuite path (`admissionPolicies.enabled=false`, `developer` user) works correctly end-to-end.** No changes to task 01.

### 1b. Round-trip with `admissionPolicies.enabled=true`

#### Attempt 1: as `developer` (helm from laptop kubeconfig)

```
helm upgrade --install <release> helm/wildfly-strict-proxy \
  --set admissionPolicies.enabled=true \
  --set admissionPolicies.chartUser=system:serviceaccount:wildfly-testsuite:test02c-helm
```

**Immediate failure at first install:**
```
Error: unable to continue with install: could not get information about the resource
ValidatingAdmissionPolicy "test02c-proxy-configmap-immutable" in namespace "":
validatingadmissionpolicies.admissionregistration.k8s.io is forbidden:
User "developer" cannot get resource "validatingadmissionpolicies" in API group
"admissionregistration.k8s.io" at the cluster scope
```

**Root cause:** `ValidatingAdmissionPolicy` and `ValidatingAdmissionPolicyBinding` are cluster-scoped resources. Any user (including `developer`) without a ClusterRole granting access to `admissionregistration.k8s.io` cannot create, get, or update them — regardless of namespace-level RBAC. Helm's server-side apply checks resource existence before creating it.

#### Attempt 2: as `kubeadmin` (cluster-admin), then upgrade as SA

With `kubeadmin` doing the first install (VAPs created), the SA token was obtained and used for upgrade:

```
SA_TOKEN=$(kubectl -n wildfly-testsuite create token test02c-helm)
helm upgrade ... --kube-token="$SA_TOKEN"
```

**Second failure:**
```
Error: UPGRADE FAILED: could not get information about the resource:
validatingadmissionpolicies.admissionregistration.k8s.io "test02c-proxy-configmap-immutable" is forbidden:
User "system:serviceaccount:wildfly-testsuite:test02c-helm" cannot get resource
"validatingadmissionpolicies" in API group "admissionregistration.k8s.io" at the cluster scope
```

A namespaced Role (even `edit`) does not grant access to cluster-scoped `admissionregistration.k8s.io` resources. Helm checks existence of every resource in the chart on every upgrade — including cluster-scoped VAPs. There is no way to deploy VAPs via a namespaced SA.

### 1c. Decision: VAPs cannot be in the same chart as namespaced resources

**The policies and the chart resources cannot coexist in a single `helm upgrade` driven by a normal user or a namespaced SA.** This is a structural constraint of Kubernetes RBAC, not a configuration gap.

**Decision: separate the delivery of VAPs from the delivery of chart resources.**

Two options, both valid:

**Option A (recommended for production):** A separate `wildfly-strict-proxy-policies` chart (or a separate values file with `--set includeVAP=true`) that a cluster-admin runs **once per cluster** (not per release). The main chart (`helm/wildfly-strict-proxy`) contains no VAPs when driven by a normal user.

**Option B (acceptable for GitOps/CI clusters):** The main chart is always driven by a cluster-admin ServiceAccount in CI (e.g. ArgoCD, Tekton). `admissionPolicies.enabled=true` is set only in that context.

**For the testsuite:** `admissionPolicies.enabled=false` (the default). No change to task 01. The policies are opt-in hardening, not required for functionality.

**Documented requirement for any deployment with policies enabled:** helm must be driven by an identity that has `get/create/update/delete` on `admissionregistration.k8s.io/validatingadmissionpolicies` at the cluster scope. A normal namespace user or namespaced SA cannot fulfil this — it requires a ClusterRole binding. This is by design.

---

## 2. Policy names and multi-release coexistence

### 2a. Names are per-deployment (no collision)

All policy and binding names are derived from `{{ include "wildfly-strict-proxy.fullname" . }}` which renders as `<deploymentName>-proxy`. For the four testsuite deployments:

| deploymentName | Policy name prefix |
|---|---|
| `service` | `service-proxy-*` |
| `backend` | `backend-proxy-*` |
| `sessionsync` | `sessionsync-proxy-*` |
| `client` | `client-proxy-*` |

No two releases share a policy name. ✅

### 2b. CEL scoping is per-deployment

All policies that guard StatefulSet resources scope their CEL expression to a specific `object.metadata.name == "<deploymentName>"` guard. A `service-proxy-replicas-ceiling` policy will not reject an update to the `backend` StatefulSet.

The `namespaceSelector` on the ingress/route/rbac policies further restricts to the chart's namespace.

### 2c. Two-release coexistence test (CRC, `developer` user, policies disabled)

```
helm upgrade --install test02c-svc1 ... --set deploymentName=test02c1
helm upgrade --install test02c-svc2 ... --set deploymentName=test02c2
```

| Resource | Release 1 | Release 2 |
|---|---|---|
| ConfigMap | `test02c1-proxy-config` | `test02c2-proxy-config` |
| Service | `test02c1-proxy` | `test02c2-proxy` |
| Deployment | `test02c1-proxy` | `test02c2-proxy` |

**Both installs succeeded. Both upgrades succeeded. Both uninstalls succeeded. No naming collision.** ✅

---

## 3. Namespace deletion with RBAC DELETE policy active

### 3a. Bug found: GC blocked by VAP

With the 02b `vap-rbac.yaml` policy active, `kubectl delete namespace` **hangs indefinitely** when the namespace contains a `*-jgroups-ping` Role or RoleBinding. The Kubernetes garbage collector (`system:serviceaccount:kube-system:generic-garbage-collector`) is not in `system:masters` or `cluster-admins`, so the `failurePolicy: Fail` VAP blocks it.

**Reproduction (CRC):** deploy RBAC VAP → create namespace with `*-jgroups-ping` Role → `oc delete project` → namespace stuck in `Terminating` forever.

**Unblock:** deleting the VAP immediately allowed the deletion to complete.

### 3b. Fix applied

The VAP expression now additionally allows the two GC identities:

```cel
|| request.userInfo.username == "system:serviceaccount:kube-system:generic-garbage-collector"
|| request.userInfo.username == "system:serviceaccount:kube-system:namespace-controller"
```

**Post-fix test (CRC):** create namespace with `*-jgroups-ping` Role, apply fixed VAP, `oc delete project` → **completes in < 5 seconds** ✅

### 3c. Note on `failurePolicy: Warn` as an alternative

Setting `failurePolicy: Warn` instead of `Fail` would avoid the namespace-deletion blockage entirely — the GC would proceed and only emit a warning event. However, it would mean a user who manually deletes the RBAC gets a warning, not a rejection. For the I8 invariant, rejection is the intent. **The fix is to widen the exemption, not to weaken the failure mode.** ✅

---

## 4. Bugs fixed in this task

| Bug | File | Fix |
|---|---|---|
| CEL compilation error in vap-ingress variable | `helm/wildfly-strict-proxy/templates/vap-ingress.yaml` | `expression: {{ include "wildfly-strict-proxy.fullname" . \| quote }}` → `expression: {{ printf "'%s'" (...) \| quote }}` (adds CEL string literal quotes) |
| `fail` guard in helm-serviceaccount.yaml crashes `helm template` | `helm/wildfly-strict-proxy/templates/helm-serviceaccount.yaml` | Guard removed; replaced with a comment documenting the requirement |
| GC blocked during namespace deletion | `helm/wildfly-strict-proxy/templates/vap-rbac.yaml` and `queue/vap-test-rbac.yaml` | Added exemptions for `generic-garbage-collector` and `namespace-controller` SAs |

---

## 5. Task 01 change request

**No change to task 01 is needed.** The testsuite runs with `admissionPolicies.enabled=false` (the chart default). The VAPs are opt-in for production hardening and are not required for testsuite correctness.

The task-01 change that would be needed IF the testsuite ran with policies enabled:
- The testsuite would need to drive helm with a cluster-admin kubeconfig token, not the `developer` user.
- This is a deployment configuration change, not a code change.
- Document it in the chart's README when task 08 (docs) is done.

---

## 6. Task 00 change request

None. The chart's default configuration (`admissionPolicies.enabled=false`) is correct. Task 00 produced the initial chart; no rework is required.

---

## 7. Task 05 note

When task 05 (testsuite wiring: chart replaces CR) is implemented, the helm install logic in `CloudWildFlyContainer.java` should explicitly set `--set admissionPolicies.enabled=false` to make the default explicit in code, so it does not accidentally activate if the default is ever changed.

---

## 8. Summary

| Item | Finding | Action taken |
|---|---|---|
| `developer` round-trip with policies disabled | ✅ works end-to-end | No change to task 01 |
| `developer` round-trip with policies enabled | ❌ blocked (cluster-scoped VAPs need cluster RBAC) | VAPs must be cluster-admin–only; normal users use `enabled=false` |
| SA-driven round-trip with policies enabled | ❌ blocked (SA also cannot manage cluster-scoped VAPs) | Same: VAPs require cluster-admin identity |
| Two releases in one namespace (no policies) | ✅ no naming collision, both sets of resources distinct | No change needed |
| Namespace deletion with RBAC VAP active | ❌ GC blocked (namespace stuck in Terminating) | Fixed: added GC SA exemptions to vap-rbac.yaml |
| vap-ingress CEL variable expression | ❌ compilation error (missing CEL string quotes) | Fixed: `printf "'%s'"` wrapper |
| `helm-serviceaccount.yaml` fail guard | ❌ crashes `helm template` unless exactly right value | Fixed: guard removed, replaced by comment |
