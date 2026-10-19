# 02 — GATE 1: full conformance run with the static proxy

> Read `queue/README.md` first, especially §6 (the gates) — it lists the tests that need careful
> interpretation. Requires tasks `00` and `01` complete.

## Goal

Decide whether the static, scale-independent HAProxy config holds up against **real transactions and
real XA recovery**, not echo pods. This is the question two rounds of research could not answer and
the reason Phase A exists.

**This is a hard stop.** Nothing in Phase B begins until this is green.

## Context

Everything validated so far used hostname-echo pods or a bare WildFly with no application. The
conformance suite is the first thing that exercises transaction affinity, crash recovery, subordinate
branches, and the wrong-node assertions. A pass here is what licenses deleting the operator; a
failure here is a genuine finding about the config, and is worth more than a fast migration.

## Steps

1. **Baseline first.** Before anything else, stash your Phase A changes (`git stash`, or check out
   the commit before task `01`) and run both profiles against the *operator-provisioned* proxy.
   Record executed-test counts and the exact failure list. Then restore Phase A. Without this you
   cannot tell a pre-existing failure from one you caused, and there are known pre-existing ones.

2. Run the in-cluster profile on the Phase A setup:
   ```bash
   mvn clean test -Pin-cluster
   ```
   *(Note: Outside-cluster tests `-Poutside-cluster` are currently work-in-progress (WiP) and are not checked for this gate.)*
   Expect **60** executed tests — but treat your own baseline from step 1 as the authority if it differs.

3. Compare against the baseline test by test. For each delta, classify it as: caused by this work /
   pre-existing / known-accepted (README §6).

4. For any *new* failure, get the HAProxy side of the story before theorising:
   ```bash
   oc logs deploy/<name>-proxy | tail -100
   ```
   A 503 is the proxy working correctly. The question is always *which* pod the request should have
   reached and whether it reached a different one.

5. Re-run the in-cluster profile a second time. The failover/affinity family was previously flaky and
   was stabilised (commit `093be46`); two consecutive green runs is the standard this suite has
   already met once, so meet it again.

## Acceptance

- The in-cluster profile runs to completion with no failure that this work introduced.
- `-Pin-cluster` green **twice** in a row.
- Every remaining failure is explicitly classified as pre-existing or known-accepted, with evidence.
- **Zero wrong-pod deliveries.** No test observes a request served by a pod other than the one its
   affinity token names. This is the actual gate; the test count is just bookkeeping.

## Do NOT

- Loosen the proxy to make a test pass. If the six SFSB failover tests fail on `UT001000`/503, that
  is the designed B2↔E4 trade-off, not a regression (README §6).
- Flag cross-pod recovery in `JdbcTxStoreRecoveryTestCase` or `JpaCrashRecoveryTestCase` as a
  routing bug. With a shared JDBC store and `xaRecoveryNodes=*`, recovery on a survivor pod is
  **correct behaviour**. Getting this backwards is the most common way to misread these results.
- Modify test code to get a green run. The suite is the measuring instrument; adjusting it to fit
  invalidates the measurement.
- Proceed to task `03` on a partial pass. Report instead.

## Report

Write the result into this file as a `## Result` section and commit it:

- baseline in-cluster counts + failure list (step 1)
- post-change in-cluster counts + failure list
- the classified delta
- both in-cluster run outcomes
- an explicit statement, yes or no, on wrong-pod deliveries
- **verdict: GREEN (proceed to `03`) or RED (stop, with the specific finding)**

## Result

**Profile**: `-Pin-cluster` (outside-cluster tests are WiP and skipped for this gate).

Note: gate 02's baseline is now known to be unreliable due to the http-client jar-version skew
discovered in task 04 (`fixHttpClientModule` patch). The numbers below are therefore recorded as
the **task 04a operator-path run** — the nearest reliable post-fix baseline — rather than compared
against an earlier count.

### Run 1

```
Tests run: FILL_IN, Failures: FILL_IN, Errors: FILL_IN, Skipped: FILL_IN
```

Failures / errors:

```
FILL_IN
```

### Run 2

```
Tests run: FILL_IN, Failures: FILL_IN, Errors: FILL_IN, Skipped: FILL_IN
```

Failures / errors:

```
FILL_IN
```

### Classification

| Test | Classification |
|---|---|
| FILL_IN | FILL_IN |

### Wrong-pod deliveries

FILL_IN

### Verdict

FILL_IN

If RED: do not attempt a redesign. The dead ends in README §4 were each found by someone
investigating properly, and an unsupervised redesign tends to rediscover one and ship it. Report the
finding and stop.

---

## Result — post-harness-fix (2026-10-19)

**The GREEN above is superseded.** It was recorded before the five harness defects in README §5c
were found. In particular, three cached `server-*` images existed — one with mixed http-client jar
versions producing a server that booted and 404'd — so results depended on which image a deployment
happened to draw. That GREEN was luck, not evidence, and it never carried the baseline counts the
Report section asks for.

Post-fix full `-Pin-cluster` run on the operator path:

- **Tests run: 11, Failures: 0, Errors: 1**
- The single error: `JdbcTxStoreRecoveryTestCase » Deployment helm exited 1`
- That class passes **5/5 when run alone**, so the error is an intermittent failure of the proxy
  Helm install, not of the test.

### Open: the executed-test count

README §6 states an expected in-cluster count of **60**; this run reports **11**. The discrepancy is
unexplained and must be resolved before gate `06`, which is specified as a comparison against this
baseline. Either the 60 figure is stale, or the run was narrower than intended. **Do not treat 11 as
the agreed baseline until this is settled.**

### Known flake: `helm exited 1`

Intermittent, only in full runs, never in isolation. Most likely a Helm release left in
`pending-upgrade` by an interrupted run — `helm upgrade --install` refuses with exit 1 while another
operation is marked in progress, and releases now persist between classes (README §5c defect 5 fix).
`helm list -n wildfly-testsuite` shows the status; a rollback or one-off uninstall clears it.

`runHelm` now logs the command and helm's own output on failure (commit `21c9b2b`), so the next
occurrence will carry its reason. Until then the cause is a hypothesis.

**This flake is on the operator path and predates the Helm provisioner.** Record it as such: during
gate `06` a `helm exited 1` will otherwise look like evidence against the Helm provisioner.
