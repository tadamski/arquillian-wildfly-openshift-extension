# 02 — Run the suite in all three modes and classify every anomaly

> Requires `01`. Read `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md` §2 and §3 before starting — the classification scheme is the
> whole point of this task, and getting it wrong wastes three hours of runs.

## Goal

Produce the evidence that answers: **does a non-strict proxy ever cause a request to be *served* by
the wrong pod?**

A test failing is not the finding. A request being served by a pod other than the one its token
names is the finding.

## Steps

1. **Capture every run to a file.** Three full runs, ~1 hour each. Do not run them concurrently.

   ```bash
   mkdir -p /tmp/proxyval
   for M in strict sticky roundrobin; do
     mvn clean test -Pin-cluster -Pprovisioner-helm -Dwildfly.proxy.mode=$M 2>&1 \
       | tee /tmp/proxyval/$M.log
   done
   ```

2. **Capture the HAProxy logs too** — they are the primary detector and they are lost when the pod
   is torn down. Before each run ends, or by streaming during it:

   ```bash
   oc logs -n wildfly-testsuite deploy/service-proxy  --tail=-1 > /tmp/proxyval/$M-proxy-service.log
   oc logs -n wildfly-testsuite deploy/backend-proxy  --tail=-1 > /tmp/proxyval/$M-proxy-backend.log
   ```

   Streaming with `oc logs -f ... &` during the run is more reliable than trying to grab them at
   the end. **If you lose these, the run has to be repeated** — budget for capturing them properly
   the first time.

3. **Count the totals correctly.** Two surefire executions per run, 93 then 13:

   ```bash
   grep -E "^\[INFO\] Tests run:|^\[ERROR\] Tests run:" /tmp/proxyval/$M.log | grep -v "in org"
   ```

4. **Classify every anomaly** into exactly one bucket from `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md` §2. For each failing test, state
   which bucket and the evidence:

   - *served by the right pod* — not an anomaly
   - *503 from the proxy* — safe; HAProxy log shows `<NOSRV>` or the server DOWN
   - *`StrictStickinessResult: failed`* — safe; the in-server check fired
   - *timeout* — availability only
   - ***served by a pod other than the token names*** — **the finding**

5. **Hunt specifically for unsafe deliveries.** From the HAProxy logs, find every request where a
   token was present and `backend/server` names a different pod, and the response was not 503:

   ```bash
   grep -E "be_[a-z]+-[0-9]+/" /tmp/proxyval/sticky-proxy-service.log | head -50
   ```

   For the `sticky` and `roundrobin` modes, also look for requests served with **no** token — the
   first call of a transaction and hint-mode SFSB are where an unsafe delivery can hide, because
   the in-server check does not fire there (`/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md` §2). The HAProxy log cannot classify those; only
   the tests' own assertions can.

6. **Cross-check against the known-unstable list** in `/home/tomek/workspace/wildfly-cloud-ejb-conformance/queue/README.md` §6 before calling
   anything a finding. `ObfuscatedRouteTestCase`, `RollingRestartTestCase`,
   `TransactionAffinityStatefulTestCase` under Helm, and the intermittent `helm exited 1` are all
   already-known noise.

7. Build the comparison table: for each of the 106 tests, pass/fail in each of the three modes.
   The set `{passes under strict, fails under sticky}` is the answer to "what does strict routing
   actually buy".

## Acceptance

- Three full runs captured, with their HAProxy logs.
- A per-test pass/fail table across the three modes.
- **Every** anomaly classified into exactly one `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md` §2 bucket, with the evidence quoted.
- An explicit, unambiguous statement: **how many unsafe deliveries were observed in each mode**,
  with the log lines if any.
- The list of tests that pass under `strict` and fail under `sticky` — the concrete value of strict
  routing.

## Do NOT

- Treat a test failure as an unsafe delivery without the evidence. Most failures will be safe
  refusals; that is the expected and interesting result.
- Fix anything.
- Modify test code.
- Re-run to "get a cleaner result". One run per mode. If a run is spoiled (lost logs, concurrent
  Maven), say so and repeat that one mode only.

## Report

Append a `## Result`:

- the three test counts
- the per-test, per-mode comparison table
- the classification of every anomaly with evidence
- **unsafe delivery count per mode** — the headline number
- the "what strict routing buys" test list
- your reading, in one paragraph: is strict routing required for correctness, or for availability?
