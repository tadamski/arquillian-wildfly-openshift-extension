# 08 — MAX ceiling guard and customer documentation

> Requires task `07`. Feeds off the decisions made in `02a`.

## Goal

Make the MAX replica ceiling safe and visible, and write the customer-facing documentation for
running EJB-over-HTTP on WildFly without the operator.

## Context

The static proxy config pre-declares `server` lines for ordinals `0..MAX-1`. Scaling beyond MAX is
**safe but silently broken**: the new pods' tokens hit `!known_route` and get 503 forever. With the
operator gone, nothing notices. The `do-resolve` escape that would have removed MAX entirely is
architecturally impossible (README §4), so MAX is permanent and must be guarded rather than removed.

## Steps

1. Right-size MAX and measure the real cost of over-provisioning. MAX is cheap in **memory**
   (HAProxy is event-driven — there is no thread per server) but **not free in DNS**: names that do
   not resolve are re-queried on the `timeout resolve` cadence, which defaults to 1s, so MAX=100 is
   roughly 95 extra queries/second *per proxy*. The two levers are **raise `timeout resolve` to
   5–10s** and **do not inflate MAX**. Health checks do *not* run for address-less servers, so they
   are not part of the idle cost — but task `00`'s identity-check design implies one backend per pod,
   so measure with that structure, not a single backend.

   Because `02b` proved the scale ceiling is now genuinely *enforced* at admission (including via the
   scale subresource), MAX no longer needs a large safety buffer. A tighter MAX is now the cheaper
   and safer default; pick it accordingly.
2. Implement the guard from `02a`/`02b` — the `ValidatingAdmissionPolicy` set. Additionally pin HPA
   `maxReplicas` ≤ MAX in the same chart if an HPA is rendered, and fail `helm install`/`upgrade`
   fast when `replicas > maxReplicas`.

2a. **Package and harden the policies** (deferred here from `02c`):
   - The policies are **cluster-scoped** and cannot be installed by a namespaced identity. Ship them
     as a separate day-0 chart (or sub-chart) installed by a cluster-admin, plus a narrow
     **ClusterRole** over `validatingadmissionpolicies` and `validatingadmissionpolicybindings` bound
     to the application chart's ServiceAccount, so ordinary `helm upgrade` works thereafter. Do not
     require cluster-admin per install.
   - **Every policy needs a positive test, not just a negative one.** Two policies previously passed
     their "rejected ✅" test for the wrong reason: a `system:serviceaccount:*` exemption that
     admitted every SA, and a CEL compile error that with `failurePolicy: Fail` rejected everything.
     For each policy assert both: the illegitimate operation is rejected **and** the legitimate one
     succeeds.
   - `failurePolicy: Fail` puts these in the cluster's critical path — a CEL bug does not degrade, it
     bricks (see the `02c` namespace-stuck-`Terminating` finding). Document that, and keep the
     system-controller exemptions (`generic-garbage-collector`, `namespace-controller`).
   - The conformance suite runs with `admissionPolicies.enabled=false`, so **the gates never exercise
     enforcement**. Add one targeted job with policies on that attempts each breakage in README §5a,
     asserts rejection, and asserts a normal install still succeeds.
3. Make a breach loud even if unpreventable: a `helm test` hook or a documented alerting rule.
4. Write the customer documentation:
   - one `helm install`, one `values.yaml` — the **customer** topology, not the testsuite's
     (README §5a)
   - what MAX is, how to choose it, what happens if exceeded and how to raise it
   - the strictness contract in customer terms: *503 means we refused to send your transaction to the
     wrong pod*, and why that is the desired behaviour
   - the invariants customers must not break, with the residual-risk list from `02a`
   - explicitly: transparent SFSB failover is **not** provided under strict routing — it is a
     deliberate trade, not a defect
5. Keep internal gaps and failing-test detail out of customer-facing docs; those belong in JIRA and
   internal notes.

## Acceptance

- Measured cost table for MAX = 10 / 50, with `timeout resolve` at its default and raised.
- The guard works: an attempt to exceed MAX is rejected — demonstrate it, via both `kubectl scale`
  and the scale subresource.
- Every policy has a passing positive **and** negative test.
- A non-cluster-admin `helm upgrade` succeeds with the policies installed.
- Documentation reviewable by someone who has never seen this queue.

## Do NOT

- Try to remove MAX. Refuted; see README §4.
- Publish internal gap analysis or failing-test lists in customer docs.

## Report

Cost table, guard demonstration, and the doc location.
