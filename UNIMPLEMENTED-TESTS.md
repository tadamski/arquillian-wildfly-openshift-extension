# Unimplemented Tests — Iterations 2 & 3

Tests that remain to be implemented from the migration plan.
Reference: `TEST-MIGRATION-PLAN.md` for full context and source test mappings.

---

## Iteration 2

### #18 — TxNoXAResourceTestCase

**What it checks:** Transaction behavior when only synchronizations are registered (no XA
resource enlisted). Verifies that commit/rollback still propagate correctly over HTTP when the
remote EJB participates via synchronization only.

**Source:** `TransactionalRemoteStatelessTestCase.rollbackWithNoXAResourceEnlistment`

**Profile:** `InClusterEjbAbstractTestCase` (client WAR + service JAR, 2 replicas)

**Classes needed:**
- `SynchronizationOnlyBean` — SLSB that registers a `TransactionSynchronization` but does not
  enlist an XA resource. Tracks whether `beforeCompletion`/`afterCompletion` were called.
- `SynchronizationOnlyRemote` — remote interface for the bean above
- Test methods: `testCommitWithNoXAResource()`, `testRollbackWithNoXAResource()`

---

### #20 — TxForwardingFailoverTestCase

**What it checks:** EJB-to-EJB forwarding with TX context under failover conditions. A
ForwardingBean starts a TX, calls a second EJB on a remote pod, then one pod is killed.
Verifies the TX is rolled back cleanly and the client gets an appropriate exception.

**Source:** `TxRemoteEJBForwardingTestCase`

**Profile:** `InClusterEjbAbstractTestCase` (client WAR + service JAR, 2 replicas)

**Classes needed:**
- Reuse existing `ForwardingBean` / `ForwardingRemote`
- Test must use `KubernetesHelper.deletePod()` to kill the forwarding target mid-TX
- Test methods: `testForwardingWithTxUnderFailover()`

**Notes:** Destructive test (kills a pod). Must wait for pod termination and verify clean TX
rollback. Consider whether HAProxy timeout (60s) is sufficient for the forwarding chain.

---

### #24 — EjbClientInterceptorTestCase

**What it checks:** Client-side EJB interceptor propagates context data over HTTP transport.
A custom `EJBClientInterceptor` attaches key/value pairs to the invocation context on the
client side; the server-side bean reads them from `EJBClientInvocationContext` and returns them.

**Source:** `ClientInterceptorReturnDataEjbOverHttpTestCase`

**Profile:** `InClusterEjbAbstractTestCase` (client WAR + service JAR, 2 replicas)

**Classes needed:**
- `ContextDataInterceptor` — implements `org.jboss.ejb.client.EJBClientInterceptor`, adds
  custom key/value to context data in `handleInvocation()`
- `ContextDataBean` / `ContextDataRemote` — SLSB that reads invocation context data and
  returns it in the result
- Registration via `META-INF/services/org.jboss.ejb.client.EJBClientInterceptor` or
  `wildfly-config.xml`
- Test methods: `testInterceptorDataPropagation()`, `testMultipleInterceptorValues()`

**Notes:** Requires careful registration — the interceptor must be on the client classloader
(inside the WAR). The service JAR must be able to read the propagated context.

---

### #31 — SuspendResumeTestCase

**What it checks:** Graceful server suspend/resume behavior. Suspends one pod via the
management API or Kubernetes eviction, verifies that no new requests reach the draining pod,
then resumes and verifies traffic returns to both pods.

**Source:** `SuspendResumeRemoteEJBTestCase`

**Profile:** `InClusterEjbAbstractTestCase` (client WAR + service JAR, 2 replicas)

**Classes needed:**
- Reuse existing `StatelessIncrementorBean` for request routing verification
- `KubernetesHelper` extensions for pod eviction / cordon / uncordon via Kubernetes API
- Alternatively: WildFly management CLI to call `:suspend()` / `:resume()` on the server
- Test methods: `testNoRequestsDuringSuspend()`, `testTrafficResumesAfterResume()`

**Notes:** Destructive test. The challenge is triggering WildFly's graceful shutdown mode
from outside — may need to exec into the pod or use the management API via route. Kubernetes
`kubectl drain` / `kubectl cordon` is an alternative but affects pod scheduling, not WildFly
suspend state. Need to decide which level of suspend to test.

---

## Iteration 3

Iteration 3 tests require Byteman integration or complex multi-server orchestration.
They should be scoped after iterations 1-2 are solid.

### JPA Crash Recovery

**What it checks:** After a server crash mid-2PC commit (during JPA persist), the recovery
manager on a replacement pod repletes the transaction from the TX log.

**Profile:** Custom profile with PV-backed TX log store and PostgreSQL datasource

**Infrastructure needed:**
- Byteman (or alternative crash injection for pods — e.g., `kill -9` at a precise point)
- PersistentVolume for the transaction log (`/opt/jboss/wildfly/standalone/data/tx-object-store`)
- PostgreSQL deployment in the namespace
- JPA entity classes + DAO bean

### TX Log Recovery on Different Pod

**What it checks:** A pending transaction left in the TX log by a crashed pod is recovered
by a different pod in the same cluster. Verifies the orphan detection and recovery manager
periodic scan.

**Profile:** Custom profile with shared PV for TX logs and 2+ replicas

**Infrastructure needed:**
- Shared PersistentVolumeClaim across pods (ReadWriteMany)
- Recovery manager configuration (`recovery-environment` subsystem)
- Way to crash a pod and verify that another pod picks up recovery

### TX Propagation Crash Recovery with Halt Injection

**What it checks:** Two-phase commit crash recovery when the coordinator halts between
prepare and commit. Uses Byteman to inject `Runtime.halt()` after `prepare()` succeeds
but before `commit()` is called on the remote participant.

**Profile:** Custom multi-service profile (coordinator + participant)

**Infrastructure needed:**
- Byteman agent loaded in the coordinator pod
- Byteman rules targeting the TX coordinator's commit path
- Shared TX log storage

### Last-Node-to-Leave DNR Cleanup

**What it checks:** When the last node in a cluster leaves, its Distributed Name Registry
(DNR) entries are cleaned up properly, and a new node joining later does not see stale
registrations.

**Profile:** Custom profile, potentially scaling replicas from 2→0→2

**Infrastructure needed:**
- Ability to scale deployment to 0 and back
- Infinispan cache inspection or DNR query API

### Obfuscated Route Handling

**What it checks:** EJB-over-HTTP works correctly when OpenShift routes use path-based
routing with obfuscated/hashed route names that differ from the deployment name.

**Profile:** Custom profile with non-default route configuration

**Infrastructure needed:**
- Custom route configuration in the WildFly CR or Helm chart
- Modified HAProxy configuration for path-based routing

### Multiple Simultaneous Deployments (>64)

**What it checks:** The extension and EJB client can handle a large number of concurrent
WildFly deployments (stress test for connection pooling, JNDI naming, cookie management).

**Profile:** Custom profile that creates 64+ WildFly CRs

**Infrastructure needed:**
- Sufficient cluster resources (CPU/memory for 64+ pods)
- Test harness that provisions and invokes beans across all deployments
- Likely needs a dedicated large cluster, not CRC
