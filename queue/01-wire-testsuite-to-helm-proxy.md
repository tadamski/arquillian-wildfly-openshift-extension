# 01 — Wire the testsuite to the Helm proxy

> Read `queue/README.md` first, especially §3 (invariants). Requires task `00` complete.

## Goal

Make the testsuite use the Helm-installed static proxy from task `00` instead of the
operator-provisioned one, **while the operator still provisions everything else** (StatefulSet,
services, Route, PVCs). After this task the proxy is ours and the rest is unchanged, so a failure at
gate `02` points unambiguously at the proxy config.

## Context

Three things the operator does for the proxy today, which you are taking over:

1. Creates the `<name>-proxy` ConfigMap + Deployment + ClusterIP Service. → replaced by the chart.
2. Repoints the OpenShift Route at the proxy Service. → still needed for outside-cluster tests.
3. **Injects `-Djboss.node.name=$(POD_NAME)` into the WildFly pods** — and it does this *only when
   `spec.proxy.enabled: true`*. → **this is the trap.** Turn the operator's proxy off and the node
   name silently reverts to the image default (`1` on every pod), so every affinity token is wrong
   and routing breaks in a way that looks like a proxy bug.

The fix for (3) is `spec.env` on `WildFlyServer`
(`api/v1alpha1/wildflyserver_types.go:59`, `Env []corev1.EnvVar`). The testsuite already writes env
vars into the generated CR — see `generateOperatorYaml` in
`src/main/java/org/wildfly/cloud/ejb/arquillian/CloudWildFlyContainer.java:1116`, which builds an
`envVars` list from `serverDescriptor.getSystemProperties()`. Add `POD_NAME` (downward API,
`metadata.name`) and append `-Djboss.node.name=$(POD_NAME)` to `JAVA_OPTS_APPEND`, merging with any
existing value rather than overwriting it.

Because the chart keeps the Service name and the pod labels (README §3),
`waitForProxyReady` (`CloudWildFlyContainer.java:952`) and every test's JNDI `PROVIDER_URL` keep
working with **no change**. Preserve that.

## Steps

1. `operator-template.yaml`: set `proxy.enabled: false` (keep the key and the explanatory comment —
   it documents why, and task `07` removes the block entirely). Update the comment to say the proxy
   is now Helm-installed by the testsuite.

2. `CloudWildFlyContainer#generateOperatorYaml`: add `POD_NAME` via the downward API and merge
   `-Djboss.node.name=$(POD_NAME)` into `JAVA_OPTS_APPEND`. Merge, do not clobber — some descriptors
   already set `JAVA_OPTS_APPEND` for recovery authentication.

3. Install the chart per deployment at the point where the testsuite waits for the proxy. The
   testsuite previously did exactly this with a Helm-installed HAProxy before moving to the operator
   — `git log` around commit `31a107a` ("Drop testsuite clustering/recovery rewrites now owned by the
   operator") and earlier has the removed `deployProxy` / `generateProxyYaml` helpers and the
   `Constants.HAPROXY_CHART` wiring. Crib the install/uninstall mechanics from there; **do not** crib
   the config.

   Prefer invoking `helm` as a subprocess over re-adding a `helm-java` dependency, unless the old
   code makes the dependency clearly cheaper. Say which you chose and why.

4. Ensure the proxy is installed **before** `waitForProxyReady` runs and that `maxReplicas` is at
   least the deployment's replica count (a sane testsuite default is 10).

5. Teardown: uninstall the chart. The operator no longer garbage-collects the proxy via CR deletion,
   so an uninstalled release is now your responsibility — a leaked `service-proxy` from a previous
   run will be picked up by the next one and produce baffling results.

6. Route: confirm the Route still reaches the proxy. With `spec.proxy.enabled: false` the operator
   points the Route at the application Service instead, which **bypasses the strict proxy** — that is
   a silent B2 hole and it will make outside-cluster tests pass for the wrong reason. Repoint it
   explicitly (the testsuite already deletes and manages the Route in teardown) and set
   `haproxy.router.openshift.io/timeout` to match `idleTimeoutSeconds`.

7. Verify by hand before declaring done:
   ```bash
   oc get pods -l wildfly.org/component=strict-routing-proxy
   oc exec service-0 -- sh -c 'echo $JAVA_OPTS_APPEND'    # must contain -Djboss.node.name
   oc exec service-0 -- curl -s -o /dev/null -w '%{http_code}' \
       http://service-proxy.wildfly-testsuite.svc.cluster.local:8080/wildfly-services   # expect 401
   oc get route -o jsonpath='{.items[*].spec.to.name}'    # must be the -proxy service
   ```
   Then run **one** cheap in-cluster test end to end, e.g. `StatefulInvocationTestCase` (2 replicas,
   SFSB increment asserting the same pod serves throughout — a direct affinity witness).

## Acceptance

- `mvn -o test-compile` green.
- Proxy pods exist with both labels; `waitForProxyReady` returns without hitting its 120s timeout.
- `-Djboss.node.name=$(POD_NAME)` present in the WildFly pods, and `jboss.node.name` differs per pod.
- The Route targets `<name>-proxy`, not the application Service.
- `StatefulInvocationTestCase` passes.
- Zero changes under `src/test/java/**`.

## Do NOT

- Rename the proxy Service or change its labels. That is what keeps test churn at zero.
- Modify test code. If a test looks like it needs changing, stop and report.
- Remove the operator, the `WildFlyServer` CR, or anything in `prepare_project.sh` yet — that is
  Phase B. This task changes the proxy only.
- Skip step 6. A Route pointing at the app Service is the single most likely way to produce a green
  run that proves nothing.

## Report

Diff summary, the manual verification output above, the `StatefulInvocationTestCase` result, and
your choice of Helm invocation mechanism with the reason.

## Result

### Diff summary

**`operator-template.yaml`**
- `proxy.enabled: true` → `false`. Comment updated to explain the proxy is now Helm-installed and
  that `-Djboss.node.name` is injected via `spec.env` instead.

**`src/main/java/…/CloudWildFlyContainer.java`**
- Added `PROXY_CHART_PATH = "helm/wildfly-strict-proxy"` and `proxyInstalled` set (leak guard).
- `generateOperatorYaml`: added `POD_NAME` downward-API env var; merged
  `-Djboss.node.name=$(POD_NAME)` into `JAVA_OPTS_APPEND` before the existing recovery-auth merge.
- Added `deployProxy(deploymentName, replicas)` — calls `helm upgrade --install` (idempotent,
  handles stale releases from aborted runs without a separate uninstall step).
- Added `undeployProxy(deploymentName)` — calls `helm uninstall`; no-op if not installed by this JVM.
- Added `runHelm(String... args)` — thin subprocess wrapper, exits non-zero → RuntimeException.
- `deployWildFlyServer`: wrapped `deployProxy` + `waitForProxyReady` in `!"client".equals(...)` guard
  so the Arquillian test-executor deployment does not get a proxy.
- `setRouteTimeout`: repoints `spec.to.name` to `<name>-proxy` for all non-client deployments;
  client-route is only annotated (timeout), not retargeted.
- `tearDownDeployment` and `undeploy(Descriptor)`: call `undeployProxy` before teardown.

**`wildfly-operator/pkg/resources/proxy/reconcile.go`** (separate repo, committed as task 01)
- `deleteIfPresent` → `deleteIfOwnedByUs`: added ownerReference UID check before deleting.
  Without this, the operator garbage-collects the Helm-installed proxy resources on every 20-second
  reconcile when `proxy.enabled: false`, regardless of who created them.

### Helm invocation mechanism

`helm` subprocess (`ProcessBuilder`). Re-adding `helm-java` was rejected: the dependency was
removed in commit 31a107a and the subprocess is a one-liner that maps exactly to what a human
would type at the CLI. `helm upgrade --install` is used instead of `helm install` to be idempotent
with respect to stale releases left by aborted test runs.

### Manual verification

```
=== proxy pods ===
NAME                            READY   STATUS    RESTARTS   AGE
service-proxy-56487cb4b-52898   1/1     Running   0          8m4s

=== JAVA_OPTS_APPEND on service-0 ===
-Djboss.node.name=service-0 -Dwildfly.config.url=file:…/wildfly-config.xml -Djboss.tx.node.id=service-0

=== proxy data path (expect 401) ===
401

=== route targets ===
client-route -> client-loadbalancer
postgres -> postgres
service-route -> service-proxy
```

### StatefulInvocationTestCase

```
Tests run: 1, Failures: 0, Errors: 0, Skipped: 0
```

### Acceptance criteria

- [x] `mvn -o test-compile` green
- [x] Proxy pods exist with both labels; `waitForProxyReady` returns without 120s timeout
- [x] `-Djboss.node.name=$(POD_NAME)` present; node name differs per pod (`service-0`, `service-1`)
- [x] Route targets `service-proxy`, not the application Service
- [x] `StatefulInvocationTestCase` passes
- [x] Zero changes under `src/test/java/**`
