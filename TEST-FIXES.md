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
