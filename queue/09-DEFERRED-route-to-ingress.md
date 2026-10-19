# 09 — DEFERRED: Route → Ingress for portability

> **Do not start this task.** It is blocked on a human answer, see README §8.

## Why it is deferred

`route.openshift.io/v1` is OpenShift-only, so every `Route` in the stack is a portability blocker for
the multi-cloud goal. `Ingress` is universal — and on OpenShift the router synthesises a Route from
an Ingress, so moving costs nothing there while unlocking AKS/EKS/GKE.

The reason to wait: the cloud team cited Azure as a place "we can't have the operator", and nobody
has pinned down what that means. Three very different answers:

- **OLM is not available** → nothing to do with Route; this task is moot.
- **Our operator uses OpenShift-only APIs** → this task is exactly the fix, and it may argue for
  *keeping* a portable operator rather than deleting it.
- **There is no support model** → a business problem, not a technical one.

Doing the work before knowing which is doing it blind. AKS is plain Kubernetes and StatefulSet is
core `apps/v1`, so whatever they meant, it was not that the StatefulSet scheme fails on Azure.

## Unblock condition

Someone asks the cloud team, in these words:

> When you say we can't have the operator on Azure — do you mean OLM isn't available, that our
> operator uses OpenShift-specific APIs, or that there's no support model?

## Sketch, for when it unblocks

1. Inventory every `Route` use: the chart, `CloudWildFlyContainer` (creation, timeout annotation,
   teardown), and the outside-cluster test path.
2. Replace with `Ingress`, templated so OpenShift and vanilla Kubernetes both work.
3. Map `haproxy.router.openshift.io/timeout` to the equivalent ingress-controller annotation —
   controller-specific, so it must be a chart value, not a hardcoded annotation.
4. Consider **Gateway API** instead: header matching and timeouts are in-spec rather than annotation
   soup, which suits strict routing better. Weigh that against its adoption curve.
5. Re-run both conformance profiles; outside-cluster is the profile that exercises this path.

## Do NOT

- Start before the question is answered.
- Assume annotation parity across ingress controllers. Timeout handling in particular differs, and
  a too-short ingress timeout will sever long-running transactions in a way that looks like a proxy
  bug.

---

## Scope widened by task `05` (2026-10-19)

This task was originally "replace the OpenShift `Route` with a portable `Ingress`". After task
`05` it also owns a hole that did not exist before.

**The `wildfly-app` chart renders no ingress of any kind** — no Route, no Ingress. The operator
created `<name>-route`; the chart does not. The conformance suite compensates in Java
(`HelmProvisioner.ensureRoute`), which keeps the harness working and leaves **customers with no
external access at all** when they install the chart.

So the chart is not yet a replacement for the operator from a customer's point of view, even
though the testsuite passes. That gap has no owner until this task is picked up.

Implications for how this task is scoped when it starts:

- It is no longer optional polish. Something must render external access, and it should be the
  chart rather than the harness.
- Render Ingress by default and Route behind an OpenShift-only flag, mirroring how `02b` handled
  the Route VAP (`admissionPolicies.openShift`). Do not make the chart OpenShift-only.
- Once the chart renders it, `HelmProvisioner.ensureRoute` and `deleteRoute` should be deleted —
  the harness should not be creating cluster resources the chart owns.
- The upstream `wildfly-charts` chart has the same Route-only limitation (task `03`, step 1), so
  contributing Ingress support upstream covers both.

Still blocked on README §8 question 1 (what "we can't have the operator on Azure" actually means),
but note that the answer now affects a real gap rather than a hypothetical portability concern.
