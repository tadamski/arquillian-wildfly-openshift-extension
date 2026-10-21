# 02 — Measure what strict routing buys, cheaply

> Requires `01`. Read `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md`
> §2 and §3 first — the classification scheme is the whole point, and getting it wrong wastes runs.

## Goal

Answer: **does a non-strict proxy ever cause a request to be *served* by the wrong pod?**

A test failing is not the finding. A request **served** by a pod other than the one its token
names is the finding.

## Budget — read this before planning anything

One full suite run is **over an hour**. Running 106 tests × 3 modes for statistics is not
acceptable and is not what this task asks for. The work is staged so that **the cheap stage may
make the expensive one unnecessary**:

| Phase | Cost | Answers |
|---|---|---|
| **A. Direct probe** | ~10 min | token-bearing requests — the majority case |
| **B. Targeted subset** | ~30 min | the token-less window, which a probe cannot reach |
| **C. Full run** | ~1 h | **only if A or B finds an unsafe delivery** |

We already have the `strict` baseline from gate `06`
(`/home/tomek/workspace/wildfly-cloud-ejb-conformance/queue/06-GATE-conformance-without-operator.md`
— 105/106). **Do not re-run `strict` for the full suite.** It is the known control.

---

## Phase A — direct probe (do this first)

The core question does not need the conformance suite at all. A loop of HTTP requests carrying a
deliberately wrong affinity token answers it directly.

1. Deploy 3 pods under each mode (`strict`, `sticky`, `roundrobin`) using the normal chart install.
2. From inside a pod in the namespace, send ~100 requests to the proxy, each carrying a token
   naming a **specific** pod:

   ```
   Cookie: JSESSIONID=probe-<n>.service-1
   StrictStickinessHost: service-1
   ```

   against `http://service-proxy.wildfly-testsuite.svc.cluster.local:8080/wildfly-services/...`

3. For each response record: HTTP status, and the `StrictStickinessHost` **response** header — that
   names the pod that actually handled it.
4. Classify each as: served by `service-1` ✅ / 503 ✅ safe / `StrictStickinessResult: failed` ✅
   safe / **served by a different pod ❌ the finding**.
5. Repeat with a token naming a pod that does **not** exist (`service-7`) — the unknown-token path.
6. Repeat while deleting `service-1` mid-loop — the pod-disappears path.

Cross-check every classification against the HAProxy `backend/server` field.

**If Phase A shows zero unsafe deliveries in all three modes**, the in-server check is holding for
every token-bearing request, and the only remaining exposure is the token-less window. Say so and
move to Phase B knowing exactly what you are looking for.

---

## Phase B — targeted subset, `sticky` only

The in-server check only fires when the client sent `StrictStickinessHost`. It does **not** send it
on the first call of a transaction (before a pin exists) or in hint-mode SFSB. Only tests that
exercise multi-invocation affinity can detect a problem there.

Run **only these classes**, and only in `sticky` mode (the realistic cloud-LB case):

```bash
mvn clean test -Pin-cluster -Pprovisioner-helm -Dwildfly.proxy.mode=sticky -Dtest=\
TransactionAffinityStatefulTestCase,\
TxAffinityAndReleaseTestCase,\
CrossServiceTransactionTestCase,\
SequentialTxIndependenceTestCase,\
SessionSurvivesTxCommitTestCase,\
StatefulStickinessTestCase,\
StatefulInvocationTestCase,\
SfsbConcurrentAccessTestCase,\
MixedBeanAffinityTestCase,\
ObfuscatedRouteTestCase,\
StatelessDistributionTestCase,\
EjbForwardingTestCase,\
CrossDeploymentLookupTestCase
```

Rationale for the selection — state it in your Result so the choice can be reviewed:
**transaction affinity**, **SFSB affinity**, and **routing** are the only three families whose
behaviour depends on which pod serves a request. Security, async, singleton, timeouts, exception
handling and the recovery tests do not discriminate between pods, so running them tells us nothing
about routing and costs most of the hour.

`roundrobin` is **not** run as a suite — Phase A establishes it as the lower bound.

Capture the HAProxy logs by **streaming during the run**; they vanish with the pod:

```bash
oc logs -f -n wildfly-testsuite deploy/service-proxy > /tmp/proxyval/sticky-proxy-service.log &
oc logs -f -n wildfly-testsuite deploy/backend-proxy > /tmp/proxyval/sticky-proxy-backend.log &
```

Compare pass/fail against the `strict` results for the same classes from gate `06`.

---

## Phase C — full run, only on a trigger

Run the full suite in `sticky` mode **only if** Phase A or B found an unsafe delivery, and then
only to establish its blast radius. If both phases are clean, a full run adds an hour and no
information — say so and stop.

---

## Acceptance

- Phase A: the probe results for all three modes, with the unsafe-delivery count per mode.
- Phase B: pass/fail for the selected classes under `sticky`, compared with `strict` from gate `06`,
  and every anomaly classified into exactly one
  `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md` §2 bucket.
- **The headline number: unsafe deliveries observed, per mode.**
- The list of tests that pass under `strict` and fail under `sticky` — the concrete value of
  strict routing.
- An explicit statement of whether Phase C was triggered, and why or why not.

## Do NOT

- Run the full suite in three modes. That is what this task exists to avoid.
- Re-run `strict` for the full suite — gate `06` is the control.
- Repeat runs for statistics. One run per configuration. If a run is spoiled (lost logs,
  concurrent Maven), say so and repeat that configuration only.
- Run Maven jobs concurrently.
- Treat a test failure as an unsafe delivery without the evidence. Most failures will be safe
  refusals — that is the expected and interesting result.
- Fix anything, or modify
  `/home/tomek/workspace/wildfly-cloud-ejb-conformance/src/test/java/**`.
- Treat a failure as a finding before checking the known-unstable list in
  `/home/tomek/workspace/wildfly-cloud-ejb-conformance/queue/README.md` §6.

## Report

Append a `## Result`: the probe tables, the Phase B comparison, every anomaly classified with its
evidence, the unsafe-delivery count per mode, the "what strict routing buys" test list, and your
one-paragraph reading — is strict routing required for correctness, or for availability?
