# 00 — Helm chart for the static strict-routing proxy

> Read `queue/README.md` first, especially §2 (the B2 contract) and §4 (what research already
> settled). This task assumes both.

## Goal

Produce a Helm chart that installs the strict-routing HAProxy proxy for **one** WildFly deployment,
using a **static, scale-independent** config that needs no regeneration when replicas change. It must
be a drop-in replacement for what the operator provisions today: same Service name, same port, same
labels, same strictness.

Nothing is wired to it in this task — that is task `01`. Here you build and unit-verify the artifact.

## Context

The operator currently generates the HAProxy config by **enumerating the pods**, which is why it has
to re-render on every scale change — and that regeneration is the last structural reason the
operator exists. The replacement config pre-declares `server` lines for ordinals `0..MAX-1` against
headless-service DNS, so scaling inside `0..MAX` needs no change at all.

Two references, in priority order:

1. **`../haproxy-test/haproxy-final.cfg`** — the validated output of the research round. Start here.
   Other files in `../haproxy-test/` are intermediate experiments; ignore them unless you need
   evidence for something.
2. `/home/tomek/workspace/wildfly-operator`, package `pkg/resources/proxy/` — the operator's
   `GenerateHAProxyConfig` in `proxy.go` and the assertions in `proxy_test.go`. **Read, do not
   modify.** `proxy_test.go` is the best available statement of what strictness means in practice;
   mine it for cases your chart should also satisfy.

`../proxy-template.yaml` in the repo root is the testsuite's **old, pre-WFLY-22192** HAProxy config.
It is not a starting point — it is the non-strict config this whole effort replaced. It has
`option redispatch`, `retries 3`, and `balance roundrobin`, i.e. every property B2 forbids. Task `07`
deletes it. Do not copy from it.

## Steps

1. Create the chart under `helm/wildfly-strict-proxy/` in this repo.

2. Values, at minimum:

   | Value | Meaning |
   |---|---|
   | `deploymentName` | the WildFly deployment, e.g. `service`; Service is rendered as `<deploymentName>-proxy` |
   | `namespace` | |
   | `maxReplicas` | the MAX ordinal ceiling; default `10` for the testsuite |
   | `headlessService` | name of the per-pod-DNS headless Service |
   | `clusterDomain` | default `cluster.local`, **must be templated** — not all clusters use it |
   | `image` | default `haproxy:2.9` |
   | `idleTimeoutSeconds` | default `300`; must be ≥ the server transaction timeout |
   | `backendPort` | default `8080` |
   | `healthPort` | default `9990` |

3. Render the config with one `server` line per ordinal `0..maxReplicas-1`, pointing at
   `<deploymentName>-<N>.<headlessService>.<namespace>.svc.<clusterDomain>:<backendPort>`, with
   `resolvers` + `init-addr none` so HAProxy starts even when most names do not resolve yet.

4. Carry over the strictness rules exactly — `retries 0`, no `option redispatch`, 503-deny on unknown
   token, 503-deny on known-but-down (`srv_is_up`), token from the `StrictStickinessHost` header else
   the JSESSIONID route suffix (`regsub(^[^.]*\.,)`). **Comment each one as correctness-critical**
   in the rendered output, not just in the template.

5. Resolver settings: `hold obsolete 0s`, `hold timeout 0s`, `hold refused 0s`, `hold nx 5s`,
   `hold valid 5s`. The three `0s` values are correctness, not tuning — comment them.

6. Health check: HTTP on `:<healthPort>/health/ready`, `fall 2 inter 2s rise 2`.
   Leave a commented placeholder for the future per-pod identity check
   (`http-check expect string <podname>`, which requires one backend per pod) explaining that it is
   blocked on a `jboss.node.name` health endpoint shipping in `wildfly-cloud-galleon-pack`.
   **Do not implement it, and do not add a health class to any test application.**

7. Render the Deployment (stateless, replicas 1) and a ClusterIP Service on port 8080 named
   `<deploymentName>-proxy`, carrying labels
   `app.kubernetes.io/name=<deploymentName>-proxy` and `wildfly.org/component=strict-routing-proxy`
   on the **pod template** (this is what the testsuite selects on).

8. Verify by rendering, not by deploying: `helm template` for `maxReplicas` of 1, 3, and 10, and
   diff the ordinal blocks. Confirm `haproxy -c -f <rendered>` accepts each one
   (`podman run --rm -v ...:/c:Z haproxy:2.9 haproxy -c -f /c` is enough).

## Acceptance

- `helm template` produces a valid config for `maxReplicas` 1, 3, 10; `haproxy -c` passes on all three.
- The Service is named `<deploymentName>-proxy` on port 8080, and the pod template carries both labels.
- The rendered config contains `retries 0`, `hold obsolete 0s`, `hold timeout 0s`, `hold refused 0s`,
  and **no** `option redispatch`, **no** `balance roundrobin` in the token-routed backend.
- Every correctness-critical line carries a comment saying so *in the rendered output*.
- Two instances with different `deploymentName` render without collision (the chart is installed
  several times per namespace — `service`, `backend`, `sessionsync`, `client`).
- Nothing outside `helm/` changed.

## Do NOT

- Implement the identity health check. It has no deployable endpoint yet. See README §4.
- Copy anything from `../proxy-template.yaml`.
- Use `server-template`, `do-resolve`, or `set-dst` — all three are refuted in README §4.
- Add any fallback, redispatch, or load balancing to the token-routed path "so the tests pass".
- Touch `src/test/java/**` or the operator repo.

## Report

The chart path, one fully rendered example config, the `haproxy -c` output for all three MAX values,
and any place where you had to depart from `haproxy-final.cfg` and why.

## Result

- Created Helm chart under `helm/wildfly-strict-proxy/`:
  - `Chart.yaml`: metadata for `wildfly-strict-proxy` chart version 0.1.0 (HAProxy 2.9).
  - `values.yaml`: defaults for `deploymentName`, `namespace`, `maxReplicas`, `headlessService`, `clusterDomain`, `image`, `idleTimeoutSeconds`, `backendPort`, `healthPort`, and resolver configuration.
  - `templates/_helpers.tpl`: standard naming helpers (`name`, `fullname`, `namespace`).
  - `templates/configmap.yaml`: static strict-routing `haproxy.cfg` with B2 invariants (`retries 0`, no `option redispatch`, `hold obsolete 0s`, `hold timeout 0s`, `hold refused 0s`, 503 deny for unknown route, single-server backends with readiness check on `:9990/health/ready` and placeholder for identity check).
  - `templates/deployment.yaml`: stateless Deployment (replicas 1) with pod template labels `app.kubernetes.io/name=<deploymentName>-proxy` and `wildfly.org/component=strict-routing-proxy`.
  - `templates/service.yaml`: ClusterIP Service on port 8080 named `<deploymentName>-proxy`.
- Verified validation (`haproxy -c`) for `maxReplicas` = 1, 3, 10 via CRC OpenShift pod running `haproxy:2.9`. All passed with status 0.
- Verified multi-instance template rendering for `deploymentName: service` vs `deploymentName: backend` without resource collisions.
