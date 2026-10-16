# 02c — FOLLOW-UP to 02b: test the policies against a real install

> Same agent as `02a`/`02b`. Short task. Still blocks Phase B.

## Goal

The policies from `02a`/`02b` were each tested in isolation, against a hand-made resource and an
impersonated identity. Two things only show up when the chart is installed for real, and both break
us rather than a hypothetical customer.

## 1. Who actually runs `helm upgrade`

`helm` executes client-side under the **user's** kubeconfig identity. It is not a ServiceAccount
unless it is driven from inside the cluster (CI pod, ArgoCD, a Job). So exempting only
`system:serviceaccount:<ns>:<deployment>-helm` means a human running `helm upgrade` from a laptop as
`developer` is **rejected**. "`service-helm` SA allowed ✅" was tested by impersonation and does not
demonstrate the realistic path.

Concrete collision: **our own testsuite runs Helm as `developer`** (task `01` shells out to `helm`
from the test JVM). With these policies active, testsuite install and teardown break.

- Do a real round-trip on CRC as `developer`: `helm install` → `helm upgrade` → `helm uninstall`,
  with every policy from `02a`/`02b` active. Report what is rejected.
- Then decide and record: either the exemption also covers a group/role usable by a human operator,
  or the testsuite is changed to run Helm through the chart SA. Say which and why.
- For production, SA-only may well be the *right* answer — it forces GitOps. If so it is a
  **documented requirement**, not a surprise at first upgrade.

## 2. `ValidatingAdmissionPolicy` is cluster-scoped

Both the policy and the binding are cluster-scoped objects. The testsuite installs the proxy chart
**four times in one namespace** (`service`, `backend`, `sessionsync`, `client`). If names are not
per-release, installs two through four collide, overwrite, or fail.

- Check the templates suffix policy and binding names per release.
- Check bindings are scoped with `namespaceSelector` / `objectSelector` so one deployment's policy
  does not govern another deployment's resources.
- Verify by installing the chart twice in one namespace and confirming both sets of policies exist
  and each governs only its own release.

## 3. Minor

Confirm `kubectl delete namespace` still completes with the I8 RBAC DELETE policy active. GC runs as
a controller SA so it is probably fine — but a namespace that cannot be deleted is a memorable way
to find out otherwise.

## Acceptance

- A real `helm install`/`upgrade`/`uninstall` round-trip as `developer` is reported, and the
  exemption decision is recorded.
- Two concurrent chart releases in one namespace coexist without policy-name collision.
- Namespace deletion confirmed working.

## Do NOT

- Weaken or disable a policy to get the round-trip to pass. If a policy blocks legitimate chart
  operation, fix the exemption, do not widen the rule.
- Change test code. If the testsuite must use a different identity, report it as a change to task
  `01` and stop.

## Report

Round-trip output, the exemption decision with reasoning, the multi-release result, and any change
needed in tasks `00`/`01`/`05`.
