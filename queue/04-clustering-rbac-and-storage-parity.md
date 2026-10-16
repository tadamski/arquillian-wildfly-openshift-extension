# 04 — Clustering (KUBE_PING) RBAC and storage parity

> Requires task `03`.

## Goal

Close the two pieces of operator behaviour that task `03` deliberately left out: the RBAC that lets
JGroups `KUBE_PING` discover peers, and the object-store/PVC layout the recovery tests depend on.
These are the quiet ones — get them wrong and the cluster looks healthy while clustering silently
degrades to single-node and recovery tests fail for reasons that appear unrelated.

**Clustering must be optional.** See "Clustering is a topology choice" below — this is a
requirement of the task, not a nice-to-have.

## Context

`KUBE_PING` discovers peers by **querying the Kubernetes API for pod endpoints**, so each pod's
ServiceAccount needs `get`/`list` on pods in its namespace. The operator creates that ServiceAccount,
Role, and RoleBinding. Without them, discovery fails, every pod forms a singleton cluster, and the
failure mode is a log line rather than a crash.

### Clustering is a topology choice, not a baseline

Do **not** hardwire clustering into the chart. A multi-replica deployment with **no** JGroups
cluster is a supported, spec-conformant, and probably common topology, because:

- **XA recovery is store-mediated, not cluster-mediated.** With a shared JDBC object store and
  `xaRecoveryNodes=*`, any surviving pod recovers a dead pod's branches by reading the same database
  table (WFLY-22192 D2/D4). No JGroups is involved in that path.
- **Affinity and strict routing need no cluster.** The route is the pod's own `jboss.node.name`; the
  server-side check compares against its own identity; the client holds the affinity map.
- **SFSB failover is the only thing clustering buys**, and it is **not spec-mandated** — the
  Enterprise Beans spec requires conversational state across invocations within a session, and
  defines `NoSuchEJBException` when the bean is gone. Surviving loss of the container is a vendor HA
  feature. WFLY-22192 E1 says so itself: with a local cache the bean is not recoverable "and the
  policy must say which is in effect."

The operator already gates this — WFLY-22192 notes both responsibilities are "gated to the
topologies that need them, so a stateless single-replica server is left untouched." The chart must
do the same, or every install forces a JGroups cluster and pod-listing RBAC on deployments that need
neither.

Storage matters because the recovery tests are split by object-store type and reading them requires
knowing which store is in play (README §6):

- **Shared JDBC store + `xaRecoveryNodes=*`** — recovery on a *different* pod is correct.
- **Per-pod file/PVC store** — recovery is pod-local; cross-pod recovery is a defect.

`FileStoreRecoveryLimitationTestCase` is a **negative** test: it passes when an orphaned per-pod
store is *not* recovered elsewhere. If storage parity is wrong you can flip that test's meaning
without it ever going red.

## Steps

0. **Fix the existing gate.** Task `03` already added `helm/wildfly-app/templates/rbac.yaml`, but it
   is gated on `{{- if gt (int .Values.deploy.replicas) 1 -}}` — i.e. it treats *multi-replica* as
   *clustered*. Those are different things: three unclustered replicas behind the strict proxy is a
   normal topology that needs no JGroups and no pod-listing RBAC. Replace that condition with the
   explicit flag below.
1. Add a `clustering.enabled` value (**default `false`**) gating every clustering-only resource:
   the ServiceAccount, Role, RoleBinding, the JGroups ping Service, and any KUBE_PING env. With it
   off, `helm template` must render **no** RBAC and **no** ping Service, and the pods must still
   start, route, and run transactions normally.
2. Read the operator's RBAC generation (`pkg/resources/`, and the `role.yaml` under `config/`) and
   reproduce ServiceAccount + Role + RoleBinding in the chart, scoped to the namespace, behind that
   flag.
3. Wire the ServiceAccount into the StatefulSet pod spec — only when clustering is enabled.
4. Verify clustering actually forms **when enabled**: bring up 3 replicas and confirm from the logs
   that the view has 3 members, not three views of 1.
4a. Verify the **unclustered** path: `clustering.enabled=false`, 3 replicas, and confirm the
   transaction and affinity tests still pass. This is the topology the chart defaults to, so it is
   the one that must not regress.
5. Reproduce the PVC layout from `storage.volumeClaimTemplate` (`3Gi` in `../operator-template.yaml`)
   and confirm each pod gets its **own** PVC with a stable name across restart.
6. Confirm the Postgres-backed shared JDBC store path still works (`../postgres/`,
   provisioned by `prepare_project.sh`).
7. Run the four recovery tests directly and confirm each behaves per its bucket:
   `JdbcTxStoreRecoveryTestCase`, `JpaCrashRecoveryTestCase`, `FileStoreRecoveryLimitationTestCase`,
   `TxRecoveryTestCase`.

## Acceptance

- With `clustering.enabled=false` (the default): no RBAC, no ServiceAccount, no ping Service in the
  rendered output, and transactions and affinity still work with 3 replicas.
- With `clustering.enabled=true`: 3 replicas form a single 3-member JGroups view.
- Each pod has its own PVC, stable across pod restart.
- The four recovery tests pass, each for the *right reason* — state which bucket each is in and what
  you observed.

## Do NOT

- **Make clustering unconditional.** XA recovery does not need it, affinity does not need it, and
  it is not required for spec conformance. Forcing a JGroups cluster and pod-listing RBAC on every
  install would be a regression against the operator, which gates both.
- Grant cluster-scoped RBAC. Namespace-scoped is what the operator does and what customers will
  accept.
- "Fix" `FileStoreRecoveryLimitationTestCase` if it starts passing trivially — check it is still
  actually exercising the orphaned-store case.

## Report

RBAC diff, the rendered output with clustering off and on, the JGroups view output, PVC listing,
and the four recovery test results with bucket classification.

Note which value the conformance testsuite needs (`clustering.enabled=true`, since it exercises
SFSB distribution) and flag that it differs from the chart default — task `05` has to set it.
