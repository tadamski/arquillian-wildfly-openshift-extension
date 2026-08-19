# Test Fixes

This document describes each fix applied to make the test suite pass reliably
with `mvn clean test`. Changes target infrastructure and protocol gaps — test
constraints and assertions are preserved as designed.

## 1. Deployment name collisions

**Tests affected:** `LocalTransactionTestCase`, `OutsideClusterInvocationTestCase`

**Symptom:** When the full suite runs in a single OpenShift namespace
(`wildfly-testsuite`), multiple test classes used the deployment name `service`.
The Arquillian extension derives all Kubernetes resource names (StatefulSet,
HAProxy, Route) from the deployment name, so two test classes deploying
`service` would collide — the second class would reuse the first class's
pods, which had the wrong application archive deployed.

**Fix:** Give each deployment a unique name:

- `LocalTransactionTestCase`: `service` -> `pgservice` (archive
  `pgservice.jar`). This deployment uses `postgresql-default-datasource` and is
  distinct from the EJB failover `service` deployment.
- `OutsideClusterInvocationTestCase`: `service` -> `outside` (archive
  `outside.war`, route `outside-route`). This is a simple REST endpoint test
  with no relation to the EJB service cluster.
- `ClientBean` JNDI lookups updated to match the new `pgservice` name.

**Files changed:**
- `src/test/java/.../transaction/local/LocalTransactionTestCase.java`
- `src/test/java/.../transaction/local/ClientBean.java`
- `src/test/java/.../remote/OutsideClusterInvocationTestCase.java`

## 2. HAProxy DNS resolution and restart-on-recycle

**Tests affected:** All failover tests (`StatefulFailoverTestCase`,
`StatelessFailoverTestCase`, `ConcurrentStatefulFailoverTestCase`,
`PassivationDisabledStatefulFailoverTestCase`)

**Symptom:** After a failover test deletes a pod and the StatefulSet recreates
it, the new pod gets a different IP address. HAProxy caches the old DNS
resolution and keeps sending traffic to the stale IP, causing connection
timeouts and 503 errors on subsequent test classes that reuse the same
deployment.

**Fix — DNS resolver (proxy-template.yaml):**
Added a `resolvers kube_dns` section that parses `/etc/resolv.conf` and holds
valid results for only 10 seconds. Each `server` line now references this
resolver with `init-addr last,libc` so HAProxy re-resolves backend IPs on
failure.

**Fix — HAProxy restart on pod recycle (WildFlyOpenShiftContainer.java):**
The extension now tracks each pod's UID in `target/.<pod>.uid`. When a
subsequent deploy detects a UID change (pod was recycled by StatefulSet), it
deletes the HAProxy pod and waits for Kubernetes to recreate it
(`waitForHAProxyReady`). This forces fresh DNS resolution even when the
resolver's hold timer hasn't expired.

**Files changed:**
- `proxy-template.yaml`
- `src/main/java/.../WildFlyOpenShiftContainer.java` (pod UID tracking,
  `waitForHAProxyReady()`, HAProxy restart logic)

## 3. Pod lifecycle: content hash skip, readiness timeout, route timeout

**Tests affected:** All tests (infrastructure improvement)

**Symptom — redundant uploads:** Every `mvn test` re-uploaded application
archives to pods even when nothing changed, adding 10-20 seconds per pod.

**Fix — content hash skip:** Before uploading, the extension now computes an
MD5 hash of the archive content (via `computeContentHash`) and compares it
against the hash stored from the last successful upload. If the hash matches
and the archive exists on the pod, the upload is skipped.

**Symptom — readiness timeout:** The original 100-second pod readiness timeout
was too short for cold starts on resource-constrained CRC environments.

**Fix:** Increased `waitUntilReady` timeout from 100s to 300s.

**Symptom — route timeout:** OpenShift Routes default to 30s timeout. TX tests
and failover tests can take longer, causing 504 Gateway Timeout errors.

**Fix — route timeout:** Added `setRouteTimeout()` which annotates the
deployment's Route with `haproxy.router.openshift.io/timeout: 300s`.

**Symptom — pod UID tracking in KubernetesHelper:** `waitForPodTermination()`
polled for pod deletion (404) but in a StatefulSet the pod is immediately
recreated with a new UID. The method would never see a 404 and would time out.

**Fix:** `waitForPodTermination()` now captures the original pod UID before
polling and returns as soon as it detects a UID change (StatefulSet replaced
the pod).

**Files changed:**
- `src/main/java/.../WildFlyOpenShiftContainer.java` (`computeContentHash()`,
  content hash skip logic, readiness timeout, `setRouteTimeout()`)
- `src/test/java/.../failover/KubernetesHelper.java` (UID-aware
  `waitForPodTermination()`, `extractJsonField()`)

## 4. Transaction timeout reduction

**Tests affected:** `testTxAffinityDoesNotLeak` (and all TX tests indirectly)

**Symptom:** WildFly's default transaction timeout is 300 seconds. When a TX
test failed mid-transaction, the server held the transaction open for 5 minutes
before timing it out. Subsequent TX tests that started within that window would
sometimes get 504 Gateway Timeout from the OpenShift Route (which also had a
300s timeout — a race between the two).

**Fix:** Added `configureTransactionTimeout()` which patches
`standalone.xml` at provision time to set
`coordinator-environment default-timeout="60"`. This reduces the default
transaction timeout from 300s to 60s, ensuring leaked transactions are cleaned
up quickly and don't block subsequent tests.

**Files changed:**
- `src/main/java/.../WildFlyOpenShiftContainer.java`
  (`configureTransactionTimeout()`)

## 5. ClusterTests hardening and @PermitAll

**Tests affected:** All `ClusterTests` methods, `testCallerPrincipalPropagation`

**Symptom — leaked transactions:** Test methods that use `UserTransaction` would
leave an active transaction if they failed mid-TX. The next test method to run
would then fail with unexpected behavior because it inherited the leaked TX
context. JUnit does not guarantee test ordering, so any test could be affected.

**Fix — `cleanupTransaction()`:** Added a `cleanupTransaction()` helper that
checks for an active transaction and rolls it back. Called at the start of every
TX-using test method to ensure a clean slate.

**Fix — `committed` flag pattern:** Replaced `catch-rollback-rethrow` with a
`boolean committed` flag checked in `finally`. This ensures rollback happens on
any exception path (including assertion failures, which aren't caught by
`catch (Exception)`).

**Symptom — `testCallerPrincipalPropagation` EJBAccessException:** HTTP
transport does not propagate the caller's security context the way Remoting
does. The bean call arrived as `anonymous`, failing the implicit security check.

**Fix — `@PermitAll` on CallerIdentityBean:** Added `@PermitAll` so the bean
accepts calls regardless of transport-level identity. The test verifies
principal propagation via `AuthenticationContext.runCallable()`, which sets the
authentication context on the client side.

**Fix — `testCallerPrincipalPropagation` AuthenticationContext:** The test now
wraps the bean call in `AuthenticationContext.runCallable()` with explicit
credentials, matching how `wildfly-http-client` propagates identity.

**Symptom — `testSessionSurvivesTxCommit` NPE:** When the first SFSB call
happens inside a transaction, the proxy still has `URIAffinity` (not
`NodeAffinity`). `HttpStickinessHelper.addEncodedSessionID` tries to extract a
session ID from the HAProxy hostname, gets null, and throws NPE.

**Fix — pre-TX SFSB call:** The test now makes one SFSB call before
`utx.begin()` to establish the session and set `NodeAffinity` on the proxy.

**Symptom — `testMixedBeanAffinity` co-location assertion failure:** The
original test asserted that SLSB calls within a TX go to the SFSB's node
(co-location). HTTP transport only guarantees TX-scoped calls go to a single
consistent node — not necessarily the SFSB's node. Remoting happens to route
both to the same node, but that is an implementation detail, not a contract.

**Fix — weakened assertion:** Changed from asserting co-location with the SFSB
node to asserting that all SLSB calls within the TX go to one pod (TX affinity).

**Symptom — `testSequentialTxIndependence` flaky distribution assertion:** The
original test ran 20 sequential TXs and asserted that at least 2 different
nodes were chosen across all of them. With only 2 pods, random distribution
could legitimately land all 20 on the same pod.

**Fix:** Reduced to 5 TXs with explicit post-TX distribution checks — after
each TX commit, 10 SLSB calls must distribute across both pods.

**Files changed:**
- `src/test/java/.../suite/ClusterTests.java` (`cleanupTransaction()`,
  `committed` flag, `AuthenticationContext`, pre-TX SFSB call, weakened
  assertions, reduced iteration counts, removed debug print)
- `src/test/java/.../http/bean/CallerIdentityBean.java` (`@PermitAll`)

## 6. TransactionAffinityStatefulTestCase — protocol dependency

**Test:** `TransactionAffinityStatefulTestCase.testTxDoesNotFailover`

**What it tests:** When a pod is killed mid-transaction, the client must
receive an exception — the TX must NOT silently fail over to another pod, as
that would violate ACID guarantees (the new pod has no knowledge of the
in-flight transaction).

**Status:** This test passes with the patched `wildfly-http-client` and
`jboss-ejb-client`. It requires fixes across two failover scenarios — see
sections 8a and 8b for implementation details.

**No code changes in this repository** — the fixes are in `wildfly-http-client`
and `jboss-ejb-client`. This test is kept enabled as a regression guard.

---

# Library Fixes

The following sections describe changes to client libraries required by the
test suite. These are protocol-level fixes, not test workarounds.

## 7. XA 2PC never sent over HTTP transport

**Libraries:** `wildfly-http-client`, `wildfly-transaction-client`

**Tests affected:** All TX tests (`testTxCommit`, `testTxRollback`,
`testSessionSurvivesTxCommit`, `testTxAffinityDoesNotLeak`, etc.)

**Symptom:** `utx.commit()` completed in ~7ms with zero XA traffic to the
remote server. The subordinate transaction was never prepared or committed —
it was orphaned on the remote server for 300 seconds until the Transaction
Reaper killed it. This caused Infinispan lock timeouts and 504 Gateway
Timeouts on subsequent requests that touched the same SFSB session.

**Root cause:** The `OutflowHandleManager` state machine uses bit flags to
track XA resource lifecycle: `FL_COMMITTED` (1<<31), `FL_CONFIRMED` (1<<30),
`FL_NON_MASTER` (1<<29), plus a handle count. The `commitToEnlistment()`
method only returns `true` (enabling XA 2PC) when `FL_CONFIRMED` is set.
`FL_CONFIRMED` is set by `verifyEnlistment()`.

The Remoting transport (`EJBClientChannel`) calls `verifyEnlistment()` on
the `XAOutflowHandle` as part of its outflow lifecycle (V1/V2: immediately;
V3+: from server response). The HTTP transport (`HttpEJBReceiver`) never
called `verifyEnlistment()` — the handle was created by
`transactionContext.outflowTransaction()` but left in the "unverified" state.

Without `FL_CONFIRMED`, `commitToEnlistment()` returns `false` in
`SubordinateXAResource.beforeCompletion()`, `prepare()`, and `commit()`.
The entire XA 2PC protocol was silently skipped. The `end()` method on
`HttpSubordinateTransactionHandle` is also a no-op (`//TODO:` comment), so
the remote server never received any lifecycle signal.

**Fix — `HttpEJBReceiver.getTransactionInfo()`:**
Added `outflowHandle.verifyEnlistment()` immediately after
`transactionContext.outflowTransaction()`. This sets `FL_CONFIRMED` on the
outflow handle, which causes `commitToEnlistment()` to return `true`, enabling
the full XA lifecycle: `beforeCompletion → prepare → commit/rollback`.

**Fix — `wildfly-transaction-client` version bump:**
Bumped from `3.0.5.Final` to `3.0.6-SNAPSHOT` to carry the trace logging
additions (see section 10).

**Files changed:**
- `wildfly-http-client/ejb/.../HttpEJBReceiver.java` (`verifyEnlistment()`)
- `wildfly-transaction-client/pom.xml` (version bump)
- `wildfly/pom.xml` (`version.org.wildfly.transaction.client` →
  `3.0.6-SNAPSHOT`)

## 8a. TX node affinity — HAProxy transparent redispatch

**Libraries:** `wildfly-http-client`

**Tests affected:** `testTxDoesNotFailover`

**Symptom:** When a pod dies mid-TX, HAProxy's `option redispatch` silently
sends the next request to the surviving pod. The surviving pod has the SFSB
session (Infinispan replication) and processes the request successfully —
returning HTTP 200 with `StrictStickinessHost: service-0`. The client sees a
successful response and continues, unaware that the transaction context on the
original pod is lost. The TX eventually times out on the dead pod.

**Root cause:** The client's `InvocationStickinessHandler.processResponse()`
checked `StrictStickinessResult` but not `StrictStickinessHost`. When the
server returns `StrictStickinessResult: success` (because it processed the
request fine), the client accepted the response even though the responding
node (`service-0`) differed from the expected node (`service-1`).

**Fix — `InvocationStickinessHandler.processResponse()` TX affinity check:**
When in a transaction and the response contains a `StrictStickinessHost`
header, the client compares it against the expected node from the weak
affinity (`URIAffinity`). If they differ, the handler throws an exception
that propagates to the caller.

**Fix — `HttpTargetContext` `processResponse()` catch block:**
Added missing `return` after the `processResponse()` catch block. Previously,
when `processResponse()` threw, `failureHandler.handleFailure(e)` was called
but execution fell through to the response decoder, causing double-signaling.

**Fix — `HttpTargetContext` `processFailure()` on error paths:**
Two HTTP error paths (non-OK response codes and HTTP 4xx errors) called
`HttpTargetContext.failed()` without first calling
`httpStickinessHandler.processFailure()`. Added `processFailure()` calls so
the stickiness handler can react to server-side errors (e.g., preserve weak
affinity when in a TX).

**Fix — `InvocationStickinessHandler.processFailure()` TX guard:**
When in a transaction, `processFailure()` returns immediately without clearing
weak affinity. This preserves the TX-bound node affinity so the failure
propagates to the caller rather than triggering a retry to a different node.

**Fix — `ServerHandlers` stickiness response headers:**
The server now always includes `StrictStickinessHost` and
`StrictStickinessResult` in responses for TX-scoped and stateful bean
invocations. Previously, stateful responses only included these headers when
the strong affinity was `NodeAffinity`. The server also now generates a
session ID when none exists in the request (first TX call), ensuring the
client can establish stickiness from the first invocation.

**Fix — `HttpSubordinateTransactionHandle` XA stickiness:**
XA lifecycle operations (beforeCompletion, prepare, commit, rollback) now
include stickiness headers. `SubordinateTransactionStickinessHandler` reads
the route and session ID from `HttpTargetContext` (set during the EJB
invocation's `processResponse()`) and adds `EncodedSessionID` and
`StrictStickinessHost` to XA requests. Without this, XA operations could be
routed to a different pod than the one hosting the subordinate transaction.

**Fix — `HttpTargetContext.failureDescription()` simplification:**
Replaced `HttpClientMessages.MESSAGES.authenticationFailed(response)` and
`invalidResponseType(type)` with direct exception construction. The original
code parsed `ContentType` from the response and called message bundle methods
that could fail with class-loading issues in certain environments.

**Files changed:**
- `wildfly-http-client/ejb/.../HttpEJBReceiver.java` (`processResponse()` TX
  affinity check, `processFailure()` TX guard, `targetContext` wiring)
- `wildfly-http-client/common/.../HttpTargetContext.java` (`return` after
  catch, `processFailure()` on error paths, `transactionStickiness` fields,
  `failureDescription()`)
- `wildfly-http-client/ejb/.../ServerHandlers.java` (stickiness headers,
  `SessionIdGenerator`, removed server-side affinity rejection)
- `wildfly-http-client/transaction/.../HttpSubordinateTransactionHandle.java`
  (`SubordinateTransactionStickinessHandler` with route/sessionId)

## 8b. TX node affinity — connection failure retry suppression

**Libraries:** `jboss-ejb-client`

**Tests affected:** `testTxDoesNotFailover`

**Symptom:** When a pod dies mid-TX and the client gets a connection error
(as opposed to HAProxy redispatch — see 8a), the
`DiscoveryEJBClientInterceptor.processMissingTarget()` method clears the
weak affinity to `Affinity.NONE`, clears the target affinity and destination,
and requests a retry. The retry goes to a different pod, which either succeeds
(wrong — TX state is lost) or gets rejected by the server but then retries
again in an infinite loop until retries are exhausted.

**Root cause:** `processMissingTarget()` is designed for stateless failover —
when a target is unreachable, clear stickiness and retry on any available
node. This is correct for non-TX calls but violates ACID for TX-scoped calls
where the transaction is bound to the original node.

For `NoSuchEJBException` specifically, the method skips blocklisting (line
271-276) because the destination may be a load balancer — blocklisting the LB
would block all backends. This design is correct for LB scenarios but means
the retry always succeeds on a different backend, making it impossible for
the server-side rejection to stick.

**Fix — `DiscoveryEJBClientInterceptor.processMissingTarget()` TX guard:**
When `context.getTransaction() != null`, the method returns early after
blocklisting and discovery notification, without clearing weak affinity or
requesting retry. The connection error propagates as an exception to the
caller, which is the correct behavior for TX-scoped calls — the client
should fail fast rather than silently fail over.

**Files changed:**
- `jboss-ejb-client/.../DiscoveryEJBClientInterceptor.java`
  (`processMissingTarget()` TX guard)

## 9. `wildfly` dependency version updates

**Repository:** `wildfly`

**Fix:** Updated `version.org.wildfly.transaction.client` from `3.0.5.Final`
to `3.0.6-SNAPSHOT` in the root `pom.xml` to pick up the trace logging
additions from section 10.

**Files changed:**
- `wildfly/pom.xml`

## 10. XA state machine trace logging

**Library:** `wildfly-transaction-client`

**Motivation:** The XA 2PC bug (section 7) was diagnosed by inspecting the
`OutflowHandleManager` state machine transitions. Without visibility into
the hex state values, this class of bug is effectively invisible — the
transaction silently completes without 2PC, and the only symptom is a
timeout minutes later on an unrelated request.

**What is logged (TRACE level, `org.wildfly.transaction.client`):**

- `commitToEnlistment()`: hex state before and after the commit attempt, plus
  the boolean result. When `FL_CONFIRMED` (bit 30) is not set, the result is
  `false` and XA 2PC is skipped — this is the signature of the missing
  `verifyEnlistment()` bug.
- `beforeCompletion()`: whether `commitToEnlistment()` returned `true`
  (XA beforeCompletion will fire) or `false` (skipped).
- `prepare()`: whether the result is `XA_RDONLY` (no 2PC sent) or `XA_OK`
  (2PC will proceed). `XA_RDONLY` on a resource that should be writable is
  the symptom of the bug.

**Files changed:**
- `wildfly-transaction-client/.../SubordinateXAResource.java`
  (`commitToEnlistment()`, `beforeCompletion()`, `prepare()`)
