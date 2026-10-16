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
