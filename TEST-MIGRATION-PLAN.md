# Test Migration Plan: Bare-metal → OpenShift

Port EJB-over-HTTP tests from upstream bare-metal test suites to this OpenShift extension,
validating `wildfly-http-client` and `jboss-ejb-client` SNAPSHOT behavior behind HAProxy on CRC.

## Sources surveyed

- **WildFly clustering/ejb/remote** — 22 test classes (failover, LB, TX affinity, suspend/resume)
- **WildFly basic/ejb/remote** — 50+ test classes (HTTP transport, TX, security, JNDI)
- **ejb-client-testsuite** — 60 test classes (failover, LB, TX in cluster, security)
- **ejb-http-openshift-poc** — 2 test classes (the original POC, now superseded by this extension)
- **tests-transactions** — 60 crash recovery test classes (Byteman-based, JPA/JMS/JCA)

## What we have (17 tests across 9 classes)

Tests are grouped by infrastructure profile to minimize pod provisioning time.
The extension's `deploy()` is idempotent — subsequent test classes reuse existing pods.

### ClusterTests (suite — 11 non-destructive tests, 1 deploy cycle)

| Test method | Status |
|-------------|--------|
| testSimpleStatefulStickiness | passing |
| testStatelessInvocation | created, untested |
| testStatefulInvocation | created, untested |
| testCallerPrincipalPropagation | created, untested |
| testTxAffinityAndRelease | created, untested |
| testTxCommit | created, untested |
| testTxRollback | created, untested |
| testSessionSurvivesTxCommit | created, untested |
| testTxAffinityDoesNotLeak | created, untested |
| testMixedBeanAffinity | created, untested |
| testSequentialTxIndependence | created, untested |

### Destructive tests (individual classes, reuse pods via idempotent deploy)

| Test | Status |
|------|--------|
| StatefulFailoverTestCase | passing |
| StatelessFailoverTestCase | blocked on JSESSIONID protocol bug |
| PassivationDisabledStatefulFailoverTestCase | created, untested |
| ConcurrentStatefulFailoverTestCase | created, untested |
| TransactionAffinityStatefulTestCase | created, untested |

### Other profiles

| Test | Status |
|------|--------|
| LocalTransactionTestCase (postgres) | passing |
| OutsideClusterInvocationTestCase (basic) | passing |
| SimpleExternalStatefulTestCase (external) | passing |

---

## Iteration 1: Must-have (17 tests — 6 existing + 11 new)

These validate the core contract: EJB over HTTP through HAProxy on OpenShift works correctly
for the scenarios real applications depend on.

### Failover & Affinity

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 1 | StatefulFailoverTestCase | WFLY-21337 | SFSB state preserved after pod death, sticky to failover pod |
| 2 | StatelessFailoverTestCase | WFLY-21337 | SLSB calls redistribute after pod death (blocked on JSESSIONID fix) |
| 3 | PassivationDisabledStatefulFailoverTestCase | PassivationDisabledRemoteStatefulEjbFailoverTestCase | `@Stateful(passivationCapable=false)` must NOT failover — throws NoSuchEJBException |
| 4 | ConcurrentStatefulFailoverTestCase | RemoteStatefulEJBConcurrentFailoverTestCase | Mid-invocation failover with slow bean — counter stays sequential |

### Transactions

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 5 | TransactionAffinityStatelessTestCase | TransactionalRemoteStatelessTestCase | Within UserTransaction, all SLSB calls go to same pod; commit/rollback propagates correctly |
| 6 | TransactionAffinityStatefulTestCase | TransactionalRemoteStatefulEJBFailoverTestCase | Mid-TX pod death throws NoSuchEJBException (TX must NOT silently failover) |
| 7 | UserTransactionHttpTestCase | HTTPEJBClientUserTransactionTestCase | Client-side UserTransaction commit/rollback over HTTP |

### HTTP transport basics

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 8 | HttpEjbInvocationTestCase | HttpRemoteEJBJndiBasedInvocationTestCase | Basic SLSB + SFSB lookup and invoke over HTTP works |
| 9 | HttpSecurityIdentityTestCase | HttpRemoteIdentityTestCase | Caller principal propagation over HTTP |

### Affinity mixing (session + TX interaction)

These test what happens when multiple affinity mechanisms overlap, conflict, or transition.
This is where "affinity leak" bugs hide — same class as the JSESSIONID cookie leak we already found.

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 10 | TxEndsSessionStaysTestCase | new (mixing) | Start TX, call SFSB, commit TX, keep calling SFSB — TX commit must not break session affinity |
| 11 | TxEndsSLSBRedistributesTestCase | new (mixing) | Within TX all SLSB calls go to one pod, after commit calls distribute again — TX affinity must not leak |
| 12 | MixedBeanTxAffinityTestCase | new (mixing) | SFSB + SLSB in same TX: both go to SFSB's node; after TX commit SLSB distributes, SFSB stays pinned |
| 13 | SequentialTxAffinityTestCase | new (mixing) | TX1 commits, TX2 starts — second TX must be free to pick a different node, not stuck on TX1's node |

### Already done (count toward Iteration 1)

| # | Test | What it proves |
|---|------|----------------|
| 14 | SimpleStatefulTestCase | SFSB session stickiness (100 calls, 2 replicas) |
| 15 | LocalTransactionTestCase | CMT MANDATORY TX propagation over HTTP with PostgreSQL |
| 16 | SimpleExternalStatefulTestCase | External-to-cluster SFSB stickiness |

**Iteration 1 total: 16 tests (6 existing + 10 new to write)**

### New beans needed for Iteration 1

- `PassivationDisabledStatefulIncrementorBean` — `@Stateful(passivationCapable=false)`
- `SlowStatefulIncrementorBean` — adds `Thread.sleep()` in `increment()` for mid-invocation failover
- `StatelessTransactionBean` — SLSB with `@TransactionAttribute(MANDATORY)` for TX affinity tests
- `TransactionCheckerSingleton` — tracks which pod committed/rolled-back a TX
- Reuses existing `Incrementor`/`Result`/`StatefulIncrementorBean`/`StatelessIncrementorBean` for mixing tests

---

## Iteration 2: Important coverage (+18 tests)

### Transaction depth

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 17 | TxRollbackPropagationTestCase | TransactionalRemoteStatelessTestCase (rollback methods) | Rollback propagates correctly to remote pod |
| 18 | TxNoXAResourceTestCase | TransactionalRemoteStatelessTestCase (rollbackWithNoXAResourceEnlistment) | TX works with only synchronizations, no XA resource |
| 19 | CrossServiceTransactionTestCase | TransactionContextRemoteCallTestCase | Client → service-A → service-B in one TX |
| 20 | TxForwardingFailoverTestCase | TxRemoteEJBForwardingTestCase | EJB-to-EJB forwarding with TX context under failover |
| 21 | BeanManagedTransactionTestCase | BeanManagedTransactionsTestCase | BMT lifecycle (begin/commit/rollback) from SLSB/SFSB/Singleton |
| 22 | TxTimeoutTestCase | TransactionTimeoutTestCase | @TransactionTimeout honored over HTTP |

### EJB client behavior

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 23 | AsyncEjbInvocationTestCase | AsyncStatelessEchoTestCase / AsyncStatefulEchoTestCase | Async remote calls over HTTP |
| 24 | EjbClientInterceptorTestCase | ClientInterceptorReturnDataEjbOverHttpTestCase | Context data propagation via client interceptor over HTTP |
| 25 | CrossDeploymentLookupTestCase | CrossDeploymentRemoteInvocationTestCase | EJB lookup across two different WARs |
| 26 | InvocationTimeoutTestCase | EJBClientInvocationTimeoutTestCase | Client timeout handling |
| 27 | CookiePathTestCase | HttpInvokerCookiePathTestCase | Cookie path correctness for HTTP invoker |

### Stateful bean lifecycle

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 28 | StatefulTimeoutTestCase | StatefulTimeoutTestCase (clustering) | @StatefulTimeout in clustered pods |
| 29 | StatefulPassivationTestCase | PassivationTestCase | Passivation/activation lifecycle callbacks fire correctly |
| 30 | StatefulRemoveTestCase | RemoveMethodOnSFSBTestCase | @Remove method handling |

### Cluster behavior

| # | Test | Source | What it proves |
|---|------|--------|----------------|
| 31 | SuspendResumeTestCase | SuspendResumeRemoteEJBTestCase | Graceful pod drain — no requests reach draining pod |
| 32 | ExceptionHandlingTestCase | ClientExceptionRemoteEJBTestCase | Non-remotable exception cause stripping |
| 33 | EjbForwardingTestCase | NonTxRemoteEJBForwardingTestCase | Server-side EJB-to-EJB call chain (no TX) |
| 34 | SecuredEjbFailoverTestCase | AuthContextRemoteStatelessEJBFailoverTestCase | Security context preserved across failover |

**Iteration 2 total: ~18 new tests**

### Infrastructure needed for Iteration 2

- Multi-service deployments (client → service-A → service-B)
- Async EJB support classes
- Client interceptor classes
- Suspend/resume via Kubernetes API (pod eviction / cordon)

---

## Iteration 3: Crash recovery & edge cases (future, scoped later)

These require Byteman or complex multi-server orchestration. Scope after iterations 1-2 are solid.

- JPA crash recovery (from tests-transactions)
- TX log recovery on different pod
- TX propagation crash recovery with halt injection
- Last-node-to-leave DNR cleanup
- Obfuscated route handling
- Multiple simultaneous deployments (>64)

### Infrastructure needed for Iteration 3

- Byteman integration (or alternative crash injection for pods)
- PV-backed TX log store
- Recovery manager configuration
