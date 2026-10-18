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
