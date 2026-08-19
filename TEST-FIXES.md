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
