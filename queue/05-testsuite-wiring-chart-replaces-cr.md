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
