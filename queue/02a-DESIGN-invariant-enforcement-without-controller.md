# 02a — DESIGN: how invariants are enforced without a controller

> Read `queue/README.md` §5a first. Requires gate `02` green. **Blocks all of Phase B.**

## Goal

Decide, invariant by invariant, what enforces each one once the operator is gone — and state plainly
what is left unenforced. Output is a decision document plus (where the answer is admission policy)
working YAML. **No refactoring in this task.**

This exists because the operator's real value was never rendering YAML; it was *continuously
enforcing* what it rendered. A chart renders once and then nothing defends it. If we cannot replace
the enforcement, "remove the operator" means "move the failure modes to the customer" — which may
still be the right call, but only if it is made with the list in hand.

## Steps

1. **Enumerate the invariants.** Start from README §5a's table, then walk
   `/home/tomek/workspace/wildfly-operator` (`pkg/resources/`, `controllers/`) and add every
   invariant the reconcile loop maintains that a one-shot render would not. Expect at least:
   node-identity injection, proxy config integrity, MAX vs. actual replicas, Route/Ingress pointing
   at the proxy, headless Service settings, KUBE_PING RBAC, storage layout.

2. For each invariant record: **what breaks**, **how loudly** (silent / logged / failed probe /
   rejected), **who can break it** (customer edit, HPA, GitOps drift, upgrade), and **what would
   catch it**.

3. **Evaluate `ValidatingAdmissionPolicy`** as the primary mechanism. Write and actually test CEL
   policies on CRC for at least:
   - reject `StatefulSet.spec.replicas > MAX`
   - reject mutation of the proxy ConfigMap by anyone but the chart
   - reject an Ingress/Route whose backend is not `<name>-proxy`

   Confirm the OpenShift/Kubernetes version floor and check it is available on AKS/EKS/GKE. Note
   that a policy in the same chart is itself deletable by a cluster-admin — say so rather than
   overclaiming.

4. **Evaluate cheaper complements** where admission policy does not fit:
   - a `helm test` hook asserting end-to-end strictness post-install
   - a startup self-check that refuses to serve on a detectably bad config
   - making a breach *loud* rather than impossible (an alert, a readiness failure)

5. **Write the residue honestly** — the invariants nothing enforces. This list, not the happy path,
   is what goes to the cloud team.

## Acceptance

- A table covering every invariant: breakage, blast radius, loudness, chosen mechanism, residual risk.
- Working, CRC-tested `ValidatingAdmissionPolicy` YAML for the three cases in step 3, or a documented
  reason each is not expressible.
- An explicit residual-risk list.
- A one-paragraph recommendation: **remove the operator / keep a reduced operator / keep it**.
  A recommendation, not a survey.

## Do NOT

- Assume the answer is "remove it". The queue is written for removal because that is the current
  direction, not because it is settled. If enforcement cannot be replaced, saying so here is the
  most valuable possible outcome of this task.
- Propose a new controller, webhook server, or sidecar. That is the operator with extra steps. If
  that is genuinely the only answer, then the honest conclusion is "keep a reduced operator".
- Start any Phase B work.

## Report

The decision document (commit it as `queue/02a-RESULT-enforcement-design.md`), the policy YAML, and a
short summary suitable for taking to the cloud team — framed as the trade they are actually making:
*here is what we stop maintaining, here is what customers can then break silently.*
