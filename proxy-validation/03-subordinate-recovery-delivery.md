# 03 — Subordinate recovery: does it need exact-pod *delivery*?

> Requires `01`. Independent of `02` — can run in parallel if someone else is doing the long runs,
> but **not** concurrently with them (one Maven job at a time).

## Goal

The other tasks in `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/` ask whether a misroute can be *served*. This task asks a different
question, and it is the one case where refusal is **not** good enough.

Top-level transaction recovery is **store-mediated**: with a shared JDBC object store and
`xaRecoveryNodes=*`, any surviving pod recovers a dead pod's branches by reading the same database
table. No routing involved, so no proxy requirement.

**Subordinate / imported-transaction recovery is different.** The recovery callback has to reach
the specific pod that prepared the branch. There is nobody else who can handle it. So:

- if the callback is **misrouted and served** → wrong
- if the callback is **refused** (503, or the in-server check) → the branch stays in-doubt

Both are failures. This is the one place where a safe refusal is still an unacceptable outcome, and
therefore the one place where strict routing might be required for *correctness* rather than
availability — **if** the path is actually exercised.

WFLY-22192 D4 flags this as a coverage gap in the testsuite. Establish whether it is real.

## Steps

1. **Establish whether the path is exercised at all.** Find where
   `HttpRemoteTransactionPeer` / `HttpSubordinateTransactionHandle` recovery callbacks are issued,
   and whether any test in the suite drives one. Start from
   `/home/tomek/workspace/wildfly-http-client/transaction/src/main/java/org/wildfly/httpclient/transaction/`.
   If no test exercises it, say so plainly — that is a legitimate and important answer, and it
   means the risk is theoretical today.

2. **Establish whether the callback carries affinity.** Read
   `SubordinateTransactionStickinessHandler` in `HttpSubordinateTransactionHandle`. It appears to
   set `StrictStickinessHost` from the per-transaction pin
   (`HttpTargetContext#transactionStickiness`, keyed `formatId:GTID`). Confirm:

   - does the recovery callback send `StrictStickinessHost`?
   - where does it get the node name from, and does that survive the coordinator restarting?

   This matters because if the callback *does* carry the token, then under a non-strict proxy the
   in-server check refuses it — safe but useless, since the branch stays in-doubt. If it does
   **not** carry the token, a misrouted callback could be served by the wrong node.

3. **If a test exercises it**, run that test in `strict` and `sticky` modes and compare. Capture the
   HAProxy log for the callback request specifically — `backend/server` tells you which pod
   received it.

4. **If no test exercises it**, construct the minimal manual scenario instead:
   - in-cluster coordinator, two pods, shared JDBC store
   - begin an XA transaction, prepare a branch on `app-1`
   - kill the coordinator (or force recovery) so a recovery callback is issued
   - observe, from the proxy log, which pod the callback reaches under each mode

   Document what you did precisely enough to repeat. If it cannot be constructed in reasonable
   time, stop and report that — do not spend a day on it.

## Acceptance

- A clear statement of whether any existing test exercises subordinate recovery over HTTP.
- Whether the recovery callback carries `StrictStickinessHost`, with the code reference.
- If reproducible: which pod receives the callback under `strict` versus `sticky`.
- A verdict on the question in the title: does subordinate recovery require exact-pod **delivery**,
  and is that requirement actually reachable in a supported configuration?

## Do NOT

- Fix anything, including the coverage gap if you find one.
- Modify test code.
- Assume the answer from the code alone if a test can demonstrate it — but equally, do not spend
  more than a few hours trying to construct a scenario. "Not currently exercised, here is why it
  would matter" is a complete and useful answer.

## Report

Append a `## Result`: the coverage answer, the code findings on the callback's affinity, any
experimental evidence, and the verdict. Flag explicitly whether this changes the conclusion of
task `02` — it is the one case that could make strict routing correctness-critical even if `02`
finds zero unsafe deliveries.
