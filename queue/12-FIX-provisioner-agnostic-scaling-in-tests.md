# 12 — Make test-side scaling provisioner-agnostic

> ⚠️ **This task is an explicitly authorised exception to the "do not modify test code" rule**
> (README §3). Tomasz granted it for this change only, after gate `06` showed the cause. The scope
> below is the whole of the exception — anything beyond it still requires asking first.

## Why

Gate `06` ran the suite under both provisioners. Helm produced exactly one non-flaky failure:

```
java.lang.RuntimeException: Failed to get WildFlyServer service: HTTP 404
    at KubernetesHelper.scaleWildFlyServer(KubernetesHelper.java:207)
    at DnrCleanupTestCase.testLookupAfterFullClusterRestart(DnrCleanupTestCase.java:80)
```

The test asks the Kubernetes API for the `WildFlyServer` **custom resource** in order to perform
its setup. Under the Helm provisioner there is no CR, so it 404s at line 80 — in the setup action,
**before the assertion ever runs**. The behaviour under test (lookup after a full cluster restart)
was never exercised.

This is not a conformance failure and not a defect in the chart or the proxy. It is a test reaching
for an operator-only API to do something the provisioner should abstract.

## Scope

Exactly three call sites, in two classes:

```
JdbcTxStoreRecoveryTestCase.java:98   scaleWildFlyServer(NS, DEPLOYMENT, 2)
DnrCleanupTestCase.java:80           scaleWildFlyServer(ns, "service", 0)
DnrCleanupTestCase.java:86           scaleWildFlyServer(ns, "service", 2)
```

**Do not change any assertion, timeout, or test logic.** Only the mechanism by which a deployment
is scaled changes.

## Steps

1. **Change `KubernetesHelper.scaleWildFlyServer` to scale whatever owns the pods**: attempt the
   `WildFlyServer` CR first; if the GET returns **404**, fall back to scaling the StatefulSet.
   `KubernetesHelper.scaleStatefulSet` (line 171) already exists and currently has **no callers** —
   reuse it rather than writing a second implementation.

   **The order matters and is not arbitrary.** Under the operator, scaling the StatefulSet directly
   would be reconciled straight back to the CR's replica count, so the CR must be tried first. A
   404 is the only condition that should trigger the fallback — any other error must still fail.

2. Rename the method to reflect what it now does (`scaleDeployment` or similar) and update the
   three call sites. Keep it one method; do not leave two near-identical scaling paths for someone
   to pick the wrong one later.

3. Log which mechanism was used, at INFO. When this misbehaves it will be in a 100-test run, and
   "scaled via CR" / "no CR, scaled StatefulSet" is the line that will explain it.

4. **Sweep for other operator-only assumptions in test code.** Ten files under `src/test/java/`
   mention `WildFlyServer`; only these two call the scaling API. Confirm the rest are comments or
   strings, and report anything that actually touches `/apis/wildfly.org/`. Finding them now is far
   cheaper than one full run per discovery.

## Acceptance

- `DnrCleanupTestCase` and `JdbcTxStoreRecoveryTestCase` run under **both** provisioners:
  ```bash
  mvn clean test -Pin-cluster -Dtest=DnrCleanupTestCase,JdbcTxStoreRecoveryTestCase
  mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=DnrCleanupTestCase,JdbcTxStoreRecoveryTestCase
  ```
- The operator path still scales via the CR — confirm from the log line, not by inference.
- The Helm path scales the StatefulSet and the pods actually come back.
- No assertion, timeout or test logic changed: `git diff src/test/java/` must show only the scaling
  mechanism.
- The sweep result is reported.

## Expect this to surface a second, real failure

Until now `DnrCleanupTestCase` has been failing in **setup** under Helm, so its actual assertion has
never executed on that path. Once scaling works, the test may fail for a genuine reason — a real
difference in how a full cluster restart behaves without the operator.

**That would be a good outcome, not a setback**: it is the finding gate `06` was meant to produce.
Do not paper over it. Report it with evidence and stop.

## Do NOT

- Change anything in `src/test/java/**` beyond the scaling mechanism. The authorisation is narrow.
- Make the fallback unconditional or try the StatefulSet first — the operator would revert it.
- Treat a non-404 error as "no CR".
- Assume green once setup works. See above.

## Report

The diff, the log lines proving each path used the mechanism it should, results on both
provisioners, the sweep result, and — if the assertion now fails under Helm — the evidence,
without a fix.

## Result

Completed.

1. **Implementation:**
   - Modified `KubernetesHelper.java`: renamed `scaleWildFlyServer` to `scaleDeployment`, updated it to attempt GET on the `WildFlyServer` CR first (`/apis/wildfly.org/v1alpha1/namespaces/%s/wildflyservers/%s`); on HTTP 404, it logs at INFO and falls back to `scaleStatefulSet`. Any non-404 error throws an exception.
   - Fixed `scaleStatefulSet` to update `spec.replicas` using `replaceFirst("\"spec\":\\{[^}]*\\}", "\"spec\":{\"replicas\":" + replicas + "}")` so that scaling from 0 replicas (where K8s `Scale` GET returns `"spec":{}`) correctly injects `spec.replicas` instead of improperly modifying `status.replicas`.
   - Updated the 3 call sites (`JdbcTxStoreRecoveryTestCase.java:98`, `DnrCleanupTestCase.java:80`, `DnrCleanupTestCase.java:86`) to call `KubernetesHelper.scaleDeployment`.
   - Added clear INFO log messages detailing the scaling mechanism used (`Scaled via WildFlyServer CR` vs `No WildFlyServer CR (HTTP 404), scaling via StatefulSet` / `Scaled via StatefulSet`).

2. **Codebase Sweep (`src/test/java`):**
   - Verified all occurrences of `WildFlyServer` across `src/test/java`:
     - 83 occurrences refer to `WildFlyServerDescriptor` (the Arquillian descriptor builder API).
     - 2 occurrences in comments (`DnrCleanupTestCase.java:77`, `TxRecoveryTestCase.java:86`).
     - Exactly 1 file (`KubernetesHelper.java`) references `/apis/wildfly.org/` or invokes scaling APIs. No other test file touches `/apis/wildfly.org/` or makes direct operator API assumptions.

3. **Verification Results:**
   - **Operator provisioner** (`mvn clean test -Pin-cluster -Dtest=DnrCleanupTestCase,JdbcTxStoreRecoveryTestCase`):
     - Log: `Scaling service via WildFlyServer CR to 0 replicas` / `Scaled service via WildFlyServer CR (HTTP 200)`
     - Log: `Scaling service via WildFlyServer CR to 2 replicas` / `Scaled service via WildFlyServer CR (HTTP 200)`
     - Result: `Tests run: 4, Failures: 0, Errors: 0, Skipped: 0` (BUILD SUCCESS).
   - **Helm provisioner** (`mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=DnrCleanupTestCase,JdbcTxStoreRecoveryTestCase`):
     - Log: `No WildFlyServer CR for service (HTTP 404), scaling via StatefulSet` / `Scaled service via StatefulSet (HTTP 200)`
     - Result: `Tests run: 4, Failures: 0, Errors: 0, Skipped: 0` (BUILD SUCCESS).
   - `DnrCleanupTestCase`'s full cluster restart and lookup assertions ran to completion and succeeded under both provisioners.
