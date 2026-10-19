# 05 — Testsuite wiring: chart install alongside CR creation

> Requires tasks `03`, `04` and **`04a`**.
>
> ⚠️ **RE-SCOPED by `04a`.** This task previously said the chart *replaces* the CR. It does not —
> both provisioning paths stay alive indefinitely. Read `04a` first: it decides the mechanism this
> task plugs into, and the operator path must still work unchanged when you are done.

## Goal

Give the Arquillian container a second provisioning path that installs the Helm chart instead of
creating a `WildFlyServer` CR, so a conformance run *can* be done with no operator at all — while
the operator path keeps working. Behaviour visible to tests must be identical under both.

## Context

All of this lives in `src/main/java/org/wildfly/cloud/ejb/arquillian/CloudWildFlyContainer.java`:

- `generateOperatorYaml` (~line 1116) loads `../operator-template.yaml`, fills in name, image,
  replicas, env, `deactivateTransactionRecovery`, and applies it.
- `waitForProxyReady` (~line 952) and `waitForProxyDataPath` (~line 990) gate the deployment on the
  proxy being genuinely routable — not merely `Ready`, but returning a real routed status (WildFly's
  `401` on `/wildfly-services`) rather than HAProxy's `503`. **Keep this logic.** It was written
  because a Ready HAProxy with all backends DOWN looks healthy and fails every test afterwards.
- Teardown deletes the CR and relies on operator garbage collection. With Helm, cleanup is yours.

`deactivateTransactionRecovery` has no operator to honour it once the CR is gone. Find what it
actually did (crash-recovery tests leave an intentionally unrecoverable XA branch, and the operator's
scale-down recovery would otherwise hold the pod forever) and decide whether the chart needs an
equivalent knob or whether removing the operator makes it moot. **Answer this explicitly** — do not
silently drop the field.

## Steps

1. Replace CR generation with a chart install (values from `WildFlyServerDescriptor`: name, image,
   replicas, env, storage).
2. Keep readiness gating exactly as-is. The labels and Service name are unchanged (README §3), so
   `waitForProxyReady` should need no edit — if it does, you changed something you should not have.
3. Rewrite teardown to `helm uninstall` plus any PVC cleanup the operator used to handle. Leaked
   releases between runs will produce results that look like real failures.
4. Resolve `deactivateTransactionRecovery` and write down the conclusion.
5. Keep Route/Ingress management pointed at `<name>-proxy`, as established in task `01` step 6.
6. `mvn -o test-compile`, then one in-cluster and one outside-cluster test end to end.

## Acceptance

- `mvn -o test-compile` green.
- No `WildFlyServer` CR is created during a run: `oc get wildflyserver` is empty.
- `waitForProxyReady` unchanged and still passing.
- Teardown leaves no releases, pods, or PVCs behind — verify with a second consecutive run.
- Zero changes under `src/test/java/**`.

## Do NOT

- Weaken `waitForProxyDataPath` into a plain Ready check.
- Modify test code.
- Delete `operator-template.yaml` or `prepare_project.sh` yet — that is task `07`, after gate `06`.

## Report

Diff summary, the `deactivateTransactionRecovery` conclusion, and evidence that two consecutive runs
leave no residue.

---

## Result

### Diff summary

| File | Change |
|---|---|
| `HelmProvisioner.java` | Stub replaced. `helm upgrade --install <name> helm/wildfly-app -f target/<name>-helm-values.yaml`; Route creation; pod-Ready + UID tracking (same contract as `OperatorProvisioner`); scale-down via `helm upgrade --reuse-values --set deploy.replicas=0`; teardown = `helm uninstall` + Route + PVC delete; `cleanup()` removes everything the JVM installed. |
| `Provisioner.java` | Two defaulted hooks: `managesProxy()` (default `false`) and `cleanup(OpenShiftClient)` (default no-op). Operator path inherits both defaults, so its behaviour is unchanged. |
| `CloudWildFlyContainer.java` | `runHelm` made `static` package-private and returns output (shared with `HelmProvisioner`); `deployProxy` skipped only when `provisioner.managesProxy()`; `stop()` calls `provisioner.cleanup`; `HelmProvisioner(yaml)` wiring. `waitForProxyReady` / `waitForProxyDataPath` untouched. |
| `helm/wildfly-app` | `deploy.configMaps` (CR parity `spec.configMaps`, mounted at `/etc/configmaps/<name>`). Needed for hollow-image archive delivery; absent from the chart before this task. |
| `src/test/java/**` | **No changes** (`git diff --stat -- 'src/test/java/**'` empty). |

### Decisions that were not in the task text

- **Route.** The chart renders none; the operator did. `HelmProvisioner.ensureRoute` creates `<name>-route` → `<name>-proxy` (app Service for `client`), with the 300s timeout annotation and the `wildfly.org/deployment` label the proxy chart's route VAP keys on.
- **Proxy.** The chart bundles the proxy sub-chart, so the release owns `<name>-proxy`. The container's standalone `deployProxy` is skipped under Helm (otherwise two releases would own one Service). `proxy.enabled=false` for `client`, as before.
- **`clustering.enabled = replicas > 1`**, not unconditional `true` as task 04's note suggested. This is the operator's gate. Single-replica servers have no jgroups subsystem and the chart's KUBE_PING boot script fails loudly there.
- **`podManagementPolicy: Parallel`**, matching the operator's StatefulSets (chart default is `OrderedReady`).
- **Image** resolved to the ImageStream digest, standing in for the operator's image-trigger annotation, so a rebuilt image rolls the StatefulSet.
- **Stale sub-chart tgz.** `helm/wildfly-app/charts/*.tgz` is git-ignored and was observed to differ from `helm/wildfly-strict-proxy` (it still had `inter 2s`). The provisioner runs `helm dependency build --skip-refresh` once per JVM so the proxy under test is the one in the tree.
- **JAVA_OPTS_APPEND** descriptor values are folded into `deploy.javaOptsAppend`; a separate env entry would shadow the chart's `-Djboss.node.name=$(POD_NAME)`.

### `deactivateTransactionRecovery` — conclusion

The field is **forwarded, not dropped**, to `deploy.deactivateTransactionRecovery`. Operator source
(`controllers/transaction_recovery.go:311`, `statefulsets/statefulset.go:165`) shows it did two things:

1. **Skip the operator's scale-down transaction recovery**, so a pod holding an intentionally
   unrecoverable XA branch (`JpaCrashRecoveryTestCase`, `FileStoreRecoveryLimitationTestCase`)
   could still be scaled down. **Moot under Helm:** nothing performs scale-down recovery without
   the operator, so a scale to 0 is never held. No chart knob is needed for this.
2. **Omit `-Djboss.tx.node.id=$(POD_NAME)`.** The chart already reproduces this from the same value
   (`_statefulset.tpl`), so forwarding preserves it.

Caveat: the chart also sets `RECOVER=false` for this value. I found no reader of that variable in
the server image (`run`, `run-utils.sh`, `standalone.xml`) or the operator. It is inert and is a
candidate for removal from the chart — left alone here as out of scope.

Consequence for gate 06: under Helm, a deployment with unrecoverable XA branches is *not* drained
by anything on scale-down. That is the intended end state (scale-down recovery is owned by the
transaction team), but it means those two tests exercise less than under the operator.

### Evidence

All runs on CRC, namespace `wildfly-testsuite`, operator scaled to 0 and all CRs deleted first.

- `mvn -o test-compile` — green. Only pre-existing deprecation warnings plus the same `createOrReplace`
  deprecation the operator path already had.
- **No CR created.** Mid-run: `oc get wildflyserver` → `No resources found`. StatefulSets, Services
  carry `managed-by: Helm`; no `ownerReferences`. Routes: `service-route → service-proxy`,
  `client-route → client`.
- **node identity.** `service-0` / `service-1`: `JAVA_OPTS_APPEND=-Djboss.node.name=service-N -Djboss.tx.node.id=service-N …`.
- **Readiness gating unchanged and passing:** log shows `Proxy ready — backend data path confirmed
  routable` and `Client-0 → service-proxy data path confirmed (HTTP 401)`.
- **In-cluster** `StatefulInvocationTestCase`: 1/1, run twice consecutively.
- **Outside-cluster** `StatelessInvocationTestCase` (`-Poutside-cluster`): 2/2 via `service-route`.
- **No residue.** After each run, `oc get wildflyserver,sts,pods,pvc,route,deploy,cm` and
  `helm list` showed nothing belonging to the suite (only `postgres` and the operator remain). Verified after
  run 1, after run 2 (consecutive), and after the outside-cluster run.
- **Operator path unchanged:** `-Pprovisioner-operator` `StatefulInvocationTestCase` 1/1 (a second
  matching class also passed 1/1), creating `WildFlyServer` CRs `client` and `service` as before.

### Not done / limits

- Only the tests above were run, not the full suite — that is gate `06`.
- Recovery tests were not run under Helm, so (1) above is reasoning from source, not observation.
- `Provisioner.cleanup` removes everything under Helm at end of JVM, whereas the operator path
  leaves scaled-to-zero deployments in place. The two paths therefore differ in inter-run state by
  design; a full-suite Helm run will redeploy every image each time, so it will be slower.
- All Helm runs were done with the operator scaled to 0. A Helm run with the operator running (and
  no CRs) was not tested; the operator only reconciles `WildFlyServer` CRs, so it should be inert, but that is unverified.

---

## Architect review of the Result (2026-10-19)

Accepted. `deactivateTransactionRecovery` was answered explicitly rather than dropped, and the
parity decisions are documented in `HelmProvisioner`'s javadoc with reasons checked against what
the operator actually produced. Two points for the record, one carried forward as a gap.

### Accepted after challenge: `clustering.enabled = replicas > 1`

Task `04` deliberately replaced exactly this condition in the chart with an explicit flag, so
re-deriving it here looked like a regression. It is not: single-replica descriptors do not get the
`ejb-dist-cache` layer, and the chart's KUBE_PING boot script fails loudly on a server with no
jgroups subsystem. The chart keeps its explicit flag (correct for customers); the harness sets it
from replica count to match the operator (correct for parity). Both are right.

**Latent coupling to watch:** `replicas > 1` is a *proxy* for "this descriptor has a jgroups
subsystem". They coincide today only because the descriptors asking for more than one replica are
the ones carrying the layer. A 2-replica descriptor without it would break — loudly, which is safe,
but deriving the flag from the descriptor's layers would be sturdier than from the replica count.

### Carried forward as a gap: the chart renders no Route

`HelmProvisioner.ensureRoute` creates `<name>-route` in Java because the chart renders nothing.
That is fine for the harness and wrong for customers: installing the chart today yields **no
external access of any kind**. The operator provided this; the chart does not, and task `09`
(Route → Ingress) is deferred pending the Azure question — so the gap currently has no owner.
Recorded in `09`.

### Smaller items

- **`RECOVER=false` is reported inert** on the strength of "I found no reader". That is weak
  evidence. Either confirm with a grep across the image's launch scripts, or drop the setting — a
  value nobody reads will mislead someone later.
- **Operator-running + Helm provisioner is untested.** Every Helm run had the operator scaled to 0.
  It should be fine (no CR to reconcile), but the dual-path design in `04a` claims the two coexist,
  so gate `06` should demonstrate it rather than assume it.
- **The per-JVM sub-chart rebuild is a deliberate workaround**, not redundant work: the packaged
  `helm/wildfly-app/charts/*.tgz` goes stale whenever the proxy chart changes, and a stale copy
  silently shipped the old `inter 2s`. Do not "optimise" it away without replacing it with
  something that refreshes the dependency.

### Verification status

One in-cluster class and one outside-cluster class, each passing twice. That is a smoke test, not
evidence of conformance — correctly so, since the full run is gate `06`. The consequence is that
**`06` now carries all the remaining risk** for Phase B, and it cannot start until the executed-test
count discrepancy in task `02`'s Result (README §6 says 60, the last run reported 11) is resolved.
A comparison gate needs an agreed denominator.
