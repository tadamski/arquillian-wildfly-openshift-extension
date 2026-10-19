# Test review — clarifications backlog

Running log of doubts raised during human review of the conformance suite. Each entry
captures a spot in the test code that wasn't self-explanatory, the explanation we settled
on, and the concrete comment (or small code change) that should be added so the next reader
doesn't have to ask.

**How this is used:** entries accumulate here during review. Once the pass is done, the whole
list is handed to the test agents as a single task: *add the "Proposed comment / action" for
each entry to the code.* Nothing here changes test behaviour on its own — it's documentation
intent plus the occasional flagged code smell.

> Keep this file git-tracked. (An earlier untracked internal note was lost in a folder move.)

## Legend
- **Location** — `file:line` (line is approximate; anchor on the code snippet).
- **Doubt** — what was unclear during review.
- **Explanation** — what the code actually does / why.
- **Proposed comment / action** — what to add to the code. `[comment]` = add a code comment;
  `[code]` = optional behaviour-preserving cleanup, only if we decide to.
- **Status** — `open` (explanation agreed, comment not yet written) / `done`.

---

## 1. Async TX-outcome poll loop is unexplained
- **Location:** `cluster/AppExceptionRollbackTestCase.java:109-116` (and the twins at `:157-165`,
  `:210-217`, plus the outside-cluster copy `ejb/outsidecluster/AppExceptionRollbackTestCase.java`).
- **Doubt:** what is the bare `for (int i = 0; i < 20; i++) { outcome = checker.getOutcome(txKey); if (outcome[2] > 0) break; }` loop for?
- **Explanation:** it's a **bounded busy-poll waiting for the server-side transaction completion
  callback**, which is asynchronous relative to the client across the HTTP hop. `TransactionCheckerBean`
  registers a `Synchronization` and counts callbacks into a 3-slot array keyed by `txKey`:
  `[0]`=`beforeCompletion`, `[1]`=`afterCompletion(COMMITTED)`, `[2]`=`afterCompletion(rolled back)`.
  After the client's `utx.commit()` throws and `cleanupTransaction()` runs, the server's
  `afterCompletion` has not necessarily fired yet — a single `getOutcome` read would race that delay
  and flake. The loop re-queries up to 20 times and breaks the instant the rollback is observed
  (`outcome[2] > 0`); the happy path exits on the first read. `getOutcome` is `@NOT_SUPPORTED` so
  polling starts no transaction. The pre-loop `new int[3]` guarantees a clean (all-zero → assertion
  fails, no NPE) value if the key was never registered.
- **Proposed comment / action:**
  - `[comment]` Above the loop: explain it polls for the async cross-JVM `afterCompletion` callback,
    and document the `outcome[]` slot meaning (0=beforeCompletion, 1=committed, 2=rolledback) once,
    referenced by all three call sites.
  - `[code]` (optional, flagged not decided) The poll is a tight spin of up to 20 back-to-back remote
    `getOutcome` round-trips — the "timeout" is incidental network latency, not a defined bound.
    Consider a short `Thread.sleep()` between iterations or an explicit deadline so the wait is
    intentional and machine-independent. Behaviour-preserving; do NOT bundle with the comment task
    unless we agree to it.
- **Status:** open

---

## `CrossServiceTransactionTestCase` — warm-up and retry scaffolding may now be dead weight

- **Where:** `src/test/java/.../incluster/transaction/CrossServiceTransactionTestCase.java`
  — `warmUpBackendProxy()` (polls the backend proxy for up to 30 s) and `lookupBackendWithRetry()`
  (3 attempts, 5 s apart).
- **Doubt:** this scaffolding looks like it was added to paper over harness defect 5 in
  `queue/README.md` §5c — `helm uninstall` of the proxy on scale-down gave each run a fresh
  ClusterIP, while the long-lived client pod kept a cached connection pool pointed at the old one.
  That produced exactly the symptom the retries absorb: the proxy is reachable by a *fresh* HTTP
  connection (the warm-up succeeds, HTTP 401) while the EJB lookup times out at TCP level.
- **Why it matters:** with the root cause fixed, up to 45 s per test method of defensive waiting is
  now masking the signal. If the underlying problem ever recurs, this scaffolding hides it.
- **Suggested action:** after a few clean full runs, remove the warm-up and the retry loop and
  confirm the class still passes 5/5. If it does not, that is itself a finding — something else is
  still unstable and we want to see it.
- **Do not bundle** with unrelated test edits; this is a deliberate removal of a workaround and
  should be its own change so it can be reverted cleanly.
- **Status:** open — do not action until gate `06`; it is not blocking.
