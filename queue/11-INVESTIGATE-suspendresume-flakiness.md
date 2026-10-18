# 11 — INVESTIGATE: `SuspendResumeTestCase` flakiness

> Investigation only. **Do not fix anything.** Report the finding and stop.

## Goal

`SuspendResumeTestCase` has become flaky. It was previously stable. Find out **where it started**
before working out why — there are two recent suspects and bisecting is far cheaper than analysis.

## Run command

Use exactly this, every time, so results are comparable:

```bash
mvn surefire:test -Pin-cluster clean test -Dtest=SuspendResumeTestCase
```

Run it **5× at each bisect point** and report a pass rate, not a single outcome. A flaky test tells
you nothing from one run.

Do not run Maven jobs concurrently — overlapping runs overwrite `target/surefire-reports/`, which
already cost us evidence in task `04`.

## Step 1 — bisect

| Point | What it is | Note |
|---|---|---|
| `847f25d` | before task `04` | |
| `0d9b928` | task `04` — `fixHttpClientModule` now swaps all four http-client jars | **delete the cached `server-*` trees when crossing this**; the commit changes what goes into the image |
| current tree | includes the untested `04a` provisioner extraction | |

Report pass rate at each. Stop and report if the answer is already clear.

## Step 2 — only once you know where

Two plausible mechanisms, in order:

1. **Suspend vs the proxy's health-check window.** A suspending pod stops accepting new requests,
   but the strict proxy only marks it DOWN after `fall 2 inter 2s` — roughly a 4-second window in
   which the proxy still routes to a pod that will not serve. Any shift in startup or readiness
   timing starts landing inside that window.
2. **Provisioning lifecycle.** `04a` moved deploy/wait/teardown/scale into `OperatorProvisioner`.
   Suspend/resume is lifecycle-sensitive, and that extraction has never been run — it was verified
   by `mvn test-compile` only.

For a failing run, capture the HAProxy log line for the failing request. The `backend/server` field
is the whole answer: it tells you whether the request was routed to the suspending pod or refused.

```bash
oc logs deploy/<name>-proxy | tail -100
```

Also capture, for the failing run: the pod's state at the time of failure, and whether the client
saw a 503 (proxy refused — correct) or a different error (routed to a pod that would not serve).

## Acceptance

- Pass rate at all three bisect points, 5 runs each.
- A statement of which change introduced it, or evidence that it predates all three.
- For at least one failure: the HAProxy `backend/server` line and the client-side error.

## Do NOT

- **Change test code.** `src/test/java/**` is the measuring instrument.
- **Change the proxy health-check timings** to make it pass. `fall 2 inter 2s rise 2` is
  deliberate — under strict routing a false DOWN aborts an in-flight transaction (README §4).
- Fix anything at all. This task ends with a finding.
- Run Maven jobs concurrently.

## Report

Append a `## Result`: the pass-rate table, which change introduced it, the HAProxy evidence, and
your reading of the mechanism. Then stop.

## Result

### Pass-rate table (5 runs each, `mvn surefire:test -Pin-cluster -Dtest=SuspendResumeTestCase`)

| Commit | Description | Pass | Fail | Rate |
|---|---|---|---|---|
| `847f25d` | before task 04 | 3 | 2 | **3/5** |
| `0d9b928` | task 04 — all four http-client jars replaced | 2 | 3 | **2/5** |
| current tree (`ed22227` + uncommitted 04a move) | 04a provisioner extraction | 1–2 | 3–4 | **≈2/5** |

**The failure predates task 04 and task 04a.** The pass rate across all three points is within
noise of the same underlying distribution (~40–60% pass). No step change is visible; this is not
a regression introduced by either of those commits.

### Failure assertion

Every failing run throws the same assertion, at line 95 — the post-resume check:

```
java.lang.AssertionError: Expected calls on both pods after resume, got: [service-1]
```

All 20 post-resume requests landed on `service-1` only. The suspended pod (`service-0`) had
been resumed via management API, but the proxy had not yet marked it back UP.

### HAProxy evidence

From `oc logs deploy/service-proxy --tail=60` captured during a failing run:

```
Server be_all/service-0 is DOWN, reason: Layer7 wrong status, code: 503, info: "Service Unavailable", check duration: 1ms. 1 active and 0 backup servers left.
[... 20 requests to be_all/service-1 during the 3 s sleep ...]
[... 20 post-resume requests, all to be_all/service-1 ...]
Server be_all/service-0 is UP, reason: Layer7 check passed, code: 200, check duration: 1ms. 2 active and 0 backup servers online.
[... subsequent requests split between service-0 and service-1 ...]
```

The `service-0 is UP` line fires **during or after** the 20-request post-resume loop, not before
it. The proxy's `rise 2 inter 2s` requires two successive passing health checks (at least 2 s
apart after the `resume` management call) before it promotes `service-0` back to active. The
test's `Thread.sleep(3000)` after `resume` is inside that window on most runs.

### Mechanism

The timing margin is structural, not a regression:

1. `suspend` causes WildFly to return 503 on `:9990/health/ready`.
2. HAProxy marks the pod DOWN after `fall 2 inter 2s` (≥ 4 s after first failed check).
3. `resume` restores the health endpoint to 200.
4. HAProxy marks the pod UP after `rise 2 inter 2s` (≥ 4 s after first passing check).
5. The test waits 3 s after `resume` before sending the 20 post-resume requests.
6. 3 s < 4 s → the proxy has not yet accumulated the two required passing checks → `service-0`
   is still DOWN → all 20 requests go to `service-1` → assertion fails.

The test passes when HAProxy happens to have fired a health check shortly before `resume` is
called, so the first passing check arrives early and the total rise time falls inside 3 s.
That is the source of the non-determinism: it depends on where in the 2 s check cycle the
resume call lands.

This is **not** a wrong-pod delivery. The proxy correctly refuses to route to a pod it still
considers DOWN. The assertion fails because the test assumes the proxy will have recovered
within 3 s, but `rise 2 inter 2s` requires up to 4 s.

### Which change introduced it

None of the three bisect commits. The failure exists at `847f25d`, before any of the recent
work. It is a pre-existing timing sensitivity in the test's `Thread.sleep(3000)` vs the
proxy's `rise 2 inter 2s` constraint.

### Stop

Investigation complete. No fix is made here.

---

## Architect correction

The investigation's mechanism is right. Two corrections to its conclusions.

### 1. The timing model

`rise 2 inter 2s` does **not** mean "≥4 s after resume". The first passing check lands anywhere in
`[0, 2s)`, the second 2 s later, so the pod is promoted in **`[2s, 4s)`**.

This matters: the Result's model ("at least 4 s") predicts the test *always* fails with a 3 s
sleep. The corrected model predicts it passes when the first check lands in the first second —
**50%** — which matches the observed 2–3 of 5. The model that fits the data is the corrected one.

### 2. It is not pre-existing — we introduced it

All three bisect points are *after* the static strict proxy landed, so the bisect could not see the
change that caused this. Comparing the two proxy configurations:

| Config | Check | Promotion window after resume | 3 s sleep |
|---|---|---|---|
| `../proxy-template.yaml` (old, pre-WFLY-22192) | `inter 1s fall 2 rise 2` | `[1s, 2s)` | always sufficient |
| `helm/wildfly-strict-proxy` (current) | `inter 2s fall 2 rise 2` | `[2s, 4s)` | sufficient ~50% |

The static config doubled the check interval. The test's 3 s margin was valid against the old
configuration and was halved without anyone noticing. `SuspendResumeTestCase` is not a badly
written test; its assumption was correct when written.

### Consequence beyond the test

Resume-to-traffic latency doubled, from `[1s, 2s)` to `[2s, 4s)`. That is real deployment
behaviour, not a harness artifact: after an administrator resumes a suspended pod, the proxy takes
up to 4 s to send it traffic again. Worth stating wherever suspend/resume is documented.

### Decision required (human)

`inter` is **not** in the load-bearing set in README §2 — `fall 2` is (a false DOWN aborts an
in-flight transaction), but the interval is tunable. Options:

1. **`inter 1s`** — restores the old margin and halves resume latency. Still `fall 2`, so two
   consecutive failures are required; this is what the pre-WFLY-22192 proxy ran in production.
   Doubles health-check traffic.
2. **Keep `inter 2s`** and accept 2–4 s resume latency; the test then needs to poll rather than
   sleep, which means changing test code.

Recommendation: **option 1.** It restores previously-shipped behaviour, needs no test change, and
the cost is health-check traffic rather than correctness. Option 2 trades a real latency
regression for a fixed interval nobody chose deliberately.

Not applied — this is a config change to the strict proxy and belongs to a human decision.
