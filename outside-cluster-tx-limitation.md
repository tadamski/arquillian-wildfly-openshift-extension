# Outside-Cluster Client-Managed Transaction Limitation

## Problem Summary

Outside-cluster tests cannot use `UserTransaction.begin()` / `commit()` from the
test-JVM side as a distributed-transaction coordinator.  Any test that does so fails
with:

```
jakarta.transaction.SystemException: WFTXN0031: Commit not allowed on imported transaction
```

or, before the `routeProviderUrl()` fix, with:

```
java.lang.IllegalArgumentException   (at HeadersHelper.putRequestHeader)
```

## Root Cause — Deep Dive

### What `RemoteTransactionContext.getUserTransaction()` does

`RemoteUserTransaction.begin()` (from `wildfly-transaction-client`) creates a
`RemoteTransaction` object in the caller's thread via `ContextTransactionManager`.
No network call is made yet — the server is not contacted.

### What happens on the first EJB call

`HttpEJBReceiver.getTransactionInfo()` detects an active `RemoteTransaction` and calls
`remoteTransaction.setLocation(serverUri)`.  This triggers
`HttpRemoteTransactionPeer.begin(timeout)`, which sends an HTTP `UT_BEGIN` request to
the server's transaction endpoint.

The server's `BeginHandler` calls `LocalTransactionContext.beginTransaction(timeout)`,
which asks Narayana to create a **top-level, locally-owned transaction** with some
global XID — call it GTX.  Narayana stores GTX in its *top-level transaction table* and
returns it.  `BeginHandler` serialises GTX and sends it back.  The client now holds an
`HttpRemoteTransactionHandle(GTX, ...)`.

The EJB HTTP request is then sent with GTX embedded in the transaction context header
(via `XidProvider.getXid()`).

### What the EJB server does with GTX

The server-side EJB handler (`HttpInvocationHandler`) receives the request with GTX and
calls `LocalTransactionContext.findOrImportTransaction(GTX, timeout)`.

This delegates to Narayana's `XAImporter.findOrImportTransaction(GTX, ...)`.

**Narayana's XAImporter only looks in the subordinate (imported) transaction table.**
GTX was placed in the *top-level* table by `beginTransaction()` — the two tables are
separate.  Narayana therefore does **not find** GTX in the subordinate table and creates
a **brand-new subordinate (imported) transaction** also identified by GTX.

The EJB method runs inside this new imported subordinate.

### What `UTCommitHandler` does

When `utx.commit()` is called, the client sends an HTTP `UT_COMMIT` request with GTX.

The server's `UTCommitHandler` calls `findOrImportTransaction(GTX, 0)`.
This time Narayana **does** find GTX — but in the **subordinate table** (the one that
was populated in the previous EJB call).  It returns the imported subordinate.

`UTCommitHandler` then calls `localTransaction.commit()`, which executes:

```java
// LocalTransaction.java
public void commit() ... {
    if (isImported()) {
        throw Log.log.commitOnImported();   // WFTXN0031
    }
    ...
}
```

`isImported()` delegates to `LocalTransactionProvider.isImported(narayanaTx)`, which
returns `true` because the transaction in hand is a `SubordinateAtomicAction`, not a
top-level `AtomicAction`.

### Why the top-level TX is stranded

The original top-level TX created by `BeginHandler` / `beginTransaction()` is never
touched after that.  It is neither committed nor rolled back by anyone and will
eventually time out.  The subordinate created by the EJB import is the one that
actually holds the enlistment of the bean's work.

### The two-table design is intentional

JTA / Narayana separates top-level from subordinate transactions by design:

- Top-level TX can be committed directly by the local TM (`commit()`).
- Subordinate (imported) TX **must** be driven by 2PC from the external coordinator:
  `XA_PREPARE` then `XA_COMMIT` (or `XA_ROLLBACK`).

`UT_COMMIT` maps to `commit()` on the local `LocalTransaction`.  That only works for a
top-level TX.  Imported subordinates must be coordinated via the XA path.

## Why It Works In-Cluster

In-cluster tests run inside a WildFly deployment (the client WAR).  The test JVM IS
WildFly, so `RemoteTransactionContext.getUserTransaction()` resolves to the server's own
Narayana TM, which IS a proper local top-level TM.  The EJB call goes out over HTTP to
the service, which receives the Xid and creates a subordinate.  `utx.commit()` on the
test side calls Narayana's local TM directly (not `UT_COMMIT` over HTTP), which then
drives 2PC over XA: `XA_PREPARE` to the remote service, then `XA_COMMIT`.  No
`UT_COMMIT` is ever sent — the "commit on imported" path is never hit.

## What Would Be Needed for Outside-Cluster TX Tests

For the outside-cluster test JVM to act as a real TX coordinator:

1. **Embedded Narayana** must be running in the test process — i.e., Narayana jars
   on the classpath, a transaction log directory configured, and the TM initialised
   before any tests run.
2. The `LocalTransactionContext` registered with `RemoteTransactionContext` must be
   backed by that embedded Narayana instance, not by the no-op built-in provider.
3. The server must be reachable for 2PC callbacks from the test JVM's coordinator
   endpoint — which means the test JVM must itself listen on a port that the WildFly
   pods inside OpenShift can reach back to.  Outside a cluster, this reverse
   connectivity does not exist.

Requirement 3 is the hard blocker: WildFly pods cannot initiate a TCP connection back
to a developer laptop to deliver the 2PC `beforeCompletion` / `prepare` / `commit`
callbacks.  Even with Narayana embedded, the distributed 2PC loop cannot close.

## Conclusion and Test Design Rule

**Outside-cluster tests must not use `UserTransaction.begin()` / `commit()` as a TX
coordinator.**

Tests that do so in-cluster because they verify TX propagation semantics (rollback-only
state crossing the wire, cross-service 2PC, etc.) should be left in the in-cluster
suite only.

The outside-cluster suite should test what is *distinct* about the Route path:

- Exception type preservation across external HAProxy (`@ApplicationException` arrives
  unwrapped, not as `EJBException`).
- Stateful affinity through the Route (session stickiness via the external cookie).
- Security / authentication through the Route (DIGEST-MD5 handshake with the gateway).
- Failover / load-balancing behaviour as seen from outside the cluster.

Tests for TX coordinator behaviour belong exclusively in the in-cluster suite:

| Outside-cluster test | Removed / trimmed | Reason |
|---|---|---|
| `AppExceptionRollbackTestCase` | TX-doom assertions removed | requires client TX |
| `RequiresNewTransactionTestCase` | outer-TX tests removed | outer TX propagation requires client TX; REQUIRES_NEW isolation is server-side behaviour, not Route-specific |
| `OutsideClusterSessionSynchronizationTestCase` | rewritten with NOT_SUPPORTED snapshot | see workaround section above |
| `SequentialTxIndependenceTestCase` | deleted | sequential client-TX isolation is a coordinator concern; between server-side CMT calls there is no state to leak |
| `BeanManagedTransactionTestCase` | investigate separately | |
| `CrossServiceTransactionTestCase` | in-cluster only | 2PC across two services requires client TM |

## Secondary Effect: SFSB Infinispan Lock Contention

When a broken `UT_BEGIN` TX holds an Infinispan SFSB lock and a subsequent EJB call
routes to the other pod, that pod tries to acquire the same lock and times out:

```
ISPN000299: Unable to acquire lock after 15 seconds for key
InfinispanBeanMetaDataKey(UUIDSessionID [...]).
Lock is held by GlobalTransaction{addr=service-1} but requestor is service-0.
```

This is a downstream consequence of the broken TX lifecycle, not a standalone Route
affinity bug.

## Workaround: NOT_SUPPORTED Snapshot Pattern for SessionSync Tests

`SessionSynchronization` callbacks (afterBegin / beforeCompletion / afterCompletion) CAN
be tested outside-cluster without a client TX coordinator, using a two-trick approach:

**Trick 1 — let the CMT TX own the full lifecycle.**
A `@TransactionAttribute(REQUIRED)` EJB call with no active client TX causes the
container to begin and commit a server-side TX around the call.  The full callback
sequence fires within that single call:
`afterBegin → business work → beforeCompletion → TX committed → afterCompletion`.

**Trick 2 — read state through a NOT_SUPPORTED getter.**
The ordinary `wasAfterBeginCalled()` / `wasBeforeCompletionCalled()` getters are also
`REQUIRED`, so calling them starts a *new* server-side TX that immediately fires
`afterBegin()`, resetting the recorded flags before the test can read them.

Adding a `@TransactionAttribute(NOT_SUPPORTED)` `getCallbackSnapshot()` method to the
bean reads all three flags in a single call that opens no TX, so the state from the
previous call is still intact.

**Rollback path — use `EJBContext.setRollbackOnly()`.**
Adding a `doWorkAndRollback()` method that calls `ctx.setRollbackOnly()` triggers the
rollback path (`afterCompletion(false)`, `beforeCompletion` NOT called) without needing
`utx.rollback()` from the client side.

This pattern was applied to `OutsideClusterSessionSynchronizationTestCase` and passes.
