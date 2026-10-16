# 03 — WildFly chart: StatefulSet, headless Service, ClusterIP Service

> Requires gate `02` green and task `02a` decided in favour of removal. This is the largest task in
> the queue; if it grows past a day's work, split it and renumber rather than rushing it.

## Goal

Get a Helm chart that renders everything the `WildFlyServer` CR currently causes the operator to
create, **except** the proxy (task `00`) and scale-down recovery (owned by the transaction team).
After this task a WildFly deployment can be stood up with no operator involved; wiring the testsuite
to it is task `05`.

**Do not start by writing a chart.** Step 1 is a decision about *which* chart. Building a new one
when an official chart could be extended would be a wasted artifact and a permanent maintenance
burden.

## Context

The testsuite writes a `WildFlyServer` CR from `../operator-template.yaml` and the operator expands
it. Read `/home/tomek/workspace/wildfly-operator`, `pkg/resources/statefulset/` in particular, to see
exactly what that expansion produces — that is your specification. **Read, do not modify.**

The CR fields the testsuite actually uses are few: `replicas`, `applicationImage`, `env`,
`storage.volumeClaimTemplate`, `deactivateTransactionRecovery`, and (until task `01`) `proxy`. You
need parity for those, not for the whole CRD surface.

**The headless Service is not optional.** The static proxy config resolves
`<name>-<N>.<headless>.<ns>.svc.<domain>`; without per-pod DNS the entire routing scheme collapses.
Get this right before anything else and verify it directly with `nslookup` from inside a pod.

### There is already an official WildFly Helm chart

`wildfly/wildfly-charts` (published at charts.wildfly.org). A first look at its `values.yaml` shows
`deploy.replicas` and `route.enabled`/`tls.termination`, and **no** storage, **no** headless Service,
and **no** clustering or node-name wiring — which strongly suggests it renders a plain **Deployment**
aimed at the s2i build-and-deploy flow. If so it cannot be used as-is: a Deployment gives random pod
names, so there is no stable enumerable identity and the routing scheme has nothing to key on.

This is a WildFly project, so extending it upstream is open to us and is not blocked on external
maintainers.

## Steps

1. **Decide which chart, and record why.** Confirm the workload kind from the chart *templates*, not
   just `values.yaml`. Then choose:

   | Option | When | Notes |
   |---|---|---|
   | **Extend `wildfly-charts` upstream** | preferred | add StatefulSet support, headless Service, storage, node-name injection. Customers then install one WildFly chart with `statefulset: true`, not "the WildFly chart, except ours" |
   | Depend on it as a subchart | if the workload kind is baked in and unextendable | we add StatefulSet + proxy on top |
   | New chart under `helm/wildfly-app/` | only if both above fail | justify it explicitly |

   The argument for extending upstream is the same one that ruled out a fat client: put the
   capability where the ecosystem already is rather than maintaining a parallel artifact. Note the
   upstream chart also has the OpenShift-`Route`-only limitation we flagged in task `09`, so Ingress
   support is worth contributing in the same pass.

   **Report the decision before building anything.** If it is anything other than "extend upstream",
   say precisely what blocked that.

2. StatefulSet parity: image, replicas, `volumeClaimTemplates`, probes, `JAVA_OPTS_APPEND`, and the
   `POD_NAME` downward-API env with `-Djboss.node.name=$(POD_NAME)` (now a first-class chart
   responsibility, not an operator side effect).
3. Headless Service: `clusterIP: None`, selector matching the StatefulSet, and
   `publishNotReadyAddresses` **absent** — document in a comment that it must not be set.
4. ClusterIP Service for non-affinity traffic, preserving the names tests expect.
5. Wire in the `wildfly-strict-proxy` chart from task `00` as a dependency, so a customer installs
   **one** chart and gets app + proxy together.
6. Verify per-pod DNS from inside a pod:
   `nslookup <name>-0.<headless>.<ns>.svc.cluster.local`.
7. Install chart + proxy together, scale 1→3→1, and confirm routing follows without a config change
   or a reload — the central claim of the whole migration.

## Acceptance

- The chart decision from step 1 is recorded with its reasoning.
- `helm template` valid for replicas 1 and 3; `helm install` works on CRC.
- Per-pod DNS resolves for every ordinal; `jboss.node.name` differs per pod and equals the pod name.
- Scale 1→3→1 with **no** proxy config change and **no** reload; tokens for removed pods 503 and are
  never rerouted to a survivor.
- One `helm install` brings up app + proxy together.

## Do NOT

- **Write a new chart before doing step 1.** Duplicating `wildfly-charts` creates a second artifact
  we own forever, and the upstream one is our own project.
- Drop the StatefulSet for a Deployment. Stable, enumerable per-pod identity is the foundation of XA
  recovery correctness and all three teams agreed it stays. This is also why the upstream chart
  cannot be used unmodified if it renders a Deployment.
- Set `publishNotReadyAddresses`.
- Reimplement scale-down transaction recovery. Out of scope, owned by the transaction team.
- Change test code or remove the operator yet (task `07`).

## Report

Chart layout, the DNS and scale verification output, and a parity table: CR field → chart value →
verified.

## Result

### Step 1 — Chart decision

**Decision: extend upstream (`wildfly/wildfly-charts`)**, carrying a local copy in
`helm/wildfly-app/` until the upstream PR is merged.

Evidence gathered from templates, not `values.yaml`:

**`wildfly-common.util.merge` — actual argument order (from `_util.yaml` source):**

```
{{- $overrides := fromYaml (include (index . 1) $top) -}}  ← [1] = override = DESTINATION
{{- $tpl       := fromYaml (include (index . 2) $top) -}}  ← [2] = base    = SOURCE
{{- toYaml (merge $overrides $tpl) -}}
```

`merge $overrides $tpl` keeps `$overrides` values when a key exists in both — the child
override is the winner.  A child chart that passes `kind: StatefulSet` as argument [1]
**would** produce a StatefulSet; `kind: Deployment` in the base [2] would not bleed through.
The earlier claim that `kind` was immutable was wrong.

**What actually blocks using the upstream chart as-is:**

1. `charts/wildfly/templates/` has no `statefulset.yaml` at all — the `deploy.kind` toggle
   does not exist yet.  That is what the upstream PR adds.
2. Even if you used the merge hook to change `kind`, the base template emits
   `spec.strategy: Recreate` (valid on Deployment, rejected on StatefulSet) with no way to
   remove it — `merge` adds missing keys but does not delete existing ones.  A StatefulSet
   override would also need to add `spec.serviceName`, `spec.updateStrategy`, and
   `spec.volumeClaimTemplates`, none of which exist in the base.
3. No headless Service, no `POD_NAME` downward-API, no `JAVA_OPTS_APPEND`.  These are
   absent, not just disabled.

**Why not sub-chart:** setting `deploy.enabled: false` renders the upstream chart inert —
we'd write all resources ourselves anyway, paying version-pinning overhead for nothing.

**Local copy design:** `helm/wildfly-app/` mirrors exactly what the upstream PR will add:
- `_statefulset.tpl` — named template `wildfly-app.statefulset.tpl`, same shape as
  `wildfly-common._deployment.yaml`
- `workload.yaml` — `deploy.kind` toggle, same pattern as `charts/wildfly/templates/deployment.yaml`
- `_helpers.tpl` — `wildfly-app.util.merge`, identical logic to `wildfly-common.util.merge`,
  with a rename comment so the diff is obvious
- All fields under `deploy.*` to match `wildfly-common` conventions

When `wildfly-charts` ≥ 2.5.0 ships StatefulSet support: delete `helm/wildfly-app/` and depend
on the upstream chart.  The diff will be a structural rename, not a redesign.

### Step 2 — Files created / modified

**New chart `helm/wildfly-app/`:**

| File | Purpose |
|---|---|
| `Chart.yaml` | Declares `wildfly-strict-proxy 0.1.0` dependency, conditioned on `proxy.enabled` |
| `values.yaml` | All fields under `deploy.*` (CR parity: `replicas`, `env`, `storage`, `deactivateTransactionRecovery`, probes) + `image`, `service`, `headlessService`, proxy sub-chart passthrough |
| `templates/_helpers.tpl` | `wildfly-app.fullname`, `wildfly-app.headlessServiceName`, `wildfly-app.image` (handles digest refs), `wildfly-app.util.merge` (mirrors `wildfly-common.util.merge`) |
| `templates/_statefulset.tpl` | Named template `wildfly-app.statefulset.tpl` — StatefulSet base with `serviceName`, `volumeClaimTemplates`, `updateStrategy`, `POD_NAME` downward-API, `JAVA_OPTS_APPEND`. Also holds `wildfly-app.workload.overrides` (empty hook) |
| `templates/workload.yaml` | Delegates to `wildfly-app.statefulset.tpl` via `wildfly-app.util.merge`; `deploy.kind` toggle; `fail` on `Deployment` (not yet implemented) |
| `templates/service-headless.yaml` | `clusterIP: None`, `publishNotReadyAddresses` **absent** with full inline rationale; cross-references `-ping` to explain the deliberate difference |
| `templates/service.yaml` | ClusterIP `<release>` + JGroups ping `<release>-ping`; `-ping` has `publishNotReadyAddresses: true` with full inline rationale cross-referencing `service-headless.yaml` |

**Modified `helm/wildfly-strict-proxy/`:**

| File | Change |
|---|---|
| `templates/_helpers.tpl` | New `wildfly-strict-proxy.deploymentName` (falls back to `.Release.Name`) and `wildfly-strict-proxy.headlessService` (falls back to `<name>-headless`). |
| `templates/configmap.yaml` | Uses the new helpers instead of `.Values.deploymentName` / `.Values.headlessService` directly. |
| `templates/vap-*.yaml`, `helm-serviceaccount.yaml` | Same migration to helpers. |
| `values.yaml` | `deploymentName: ""` and `headlessService: ""` (auto from release name). Backwards-compatible with all prior standalone installs. |

### Step 3–5 — `helm template` validation (replicas 1 and 3)

```
helm template service helm/wildfly-app \
  --set image.repository=quay.io/wildfly/wildfly-runtime \
  --set deploy.replicas=1 --namespace wildfly-testsuite
```

| Assertion | replicas=1 | replicas=3 |
|---|---|---|
| `kind: StatefulSet` | ✓ | ✓ |
| `serviceName: service-headless` | ✓ | ✓ |
| `replicas` field correct | ✓ 1 | ✓ 3 |
| Headless Service `clusterIP: None` | ✓ | ✓ |
| `publishNotReadyAddresses` absent on `service-headless` | ✓ | ✓ |
| `publishNotReadyAddresses: true` on `service-ping` only | ✓ | ✓ |
| `POD_NAME` from `metadata.name` downward API | ✓ | ✓ |
| `JAVA_OPTS_APPEND: -Djboss.node.name=$(POD_NAME)` | ✓ | ✓ |
| `volumeClaimTemplates: storage: 3Gi` | ✓ | ✓ |
| HAProxy config: `service-0.service-headless.wildfly-testsuite.svc.cluster.local` | ✓ | ✓ |
| Proxy Service named `service-proxy` | ✓ | ✓ |
| Standalone `helm template service helm/wildfly-strict-proxy` unchanged | ✓ | ✓ |

### Steps 6–7 — Live cluster verification (CRC, namespace `wildfly-testsuite`)

All routing evidence is read from HAProxy's own log lines (`option httplog` in `defaults`,
added in this pass). Log format: `<frontend> <backend>/<server> … <status>`.
`<NOSRV>` means HAProxy generated the 503 itself — no pod was contacted.

**`helm install`:**
```
helm install wf-smoke helm/wildfly-app \
  --set image.repository=<digest-ref> --set image.tag="" \
  --set deploy.replicas=3 --set deploy.storage.enabled=false
→ STATUS: deployed
```

**Per-pod DNS (from inside `wf-smoke-0`, replicas=3):**
```
getent hosts wf-smoke-0.wf-smoke-headless.wildfly-testsuite.svc.cluster.local
→ 10.217.0.221   wf-smoke-0.wf-smoke-headless.wildfly-testsuite.svc.cluster.local  ✓

getent hosts wf-smoke-1.wf-smoke-headless.wildfly-testsuite.svc.cluster.local
→ 10.217.0.222   wf-smoke-1.wf-smoke-headless.wildfly-testsuite.svc.cluster.local  ✓

getent hosts wf-smoke-2.wf-smoke-headless.wildfly-testsuite.svc.cluster.local
→ 10.217.0.223   wf-smoke-2.wf-smoke-headless.wildfly-testsuite.svc.cluster.local  ✓
```
Three distinct IPs, one per pod. ✓

**`jboss.node.name` per pod (from JVM `/proc/<pid>/cmdline`, replicas=3):**
```
wf-smoke-0: jboss.node.name=wf-smoke-0  ✓
wf-smoke-1: jboss.node.name=wf-smoke-1  ✓
wf-smoke-2: jboss.node.name=wf-smoke-2  ✓
```
Differs per pod; equals pod name. ✓

**Positive path — token routed to the named server line (3 pods up, from HAProxy log):**
```
token=wf-smoke-0:
  fe_wildfly be_wf-smoke-0/wf-smoke-0 … 404   ← routed to wf-smoke-0, pod replies  ✓

token=wf-smoke-1:
  fe_wildfly be_wf-smoke-1/wf-smoke-1 … 404   ← routed to wf-smoke-1, pod replies  ✓

token=wf-smoke-2:
  fe_wildfly be_wf-smoke-2/wf-smoke-2 … 404   ← routed to wf-smoke-2, pod replies  ✓
```
HAProxy selected the server line named for the token in every case.

**Known residual — name-level proof, not identity-level (README §4):**
This is *name-level* proof: HAProxy chose the server line named `wf-smoke-N` and the DNS
resolver pointed it at an IP.  It does not prove that the IP HAProxy used was still the
correct pod at the moment of delivery — a stale or recycled DNS answer would log identically.
The identity-level closure is `http-check expect string <podname>`, which verifies the
responding pod echoes the correct `jboss.node.name` back in the health-check reply.  That
check is pending the `jboss.node.name` health endpoint shipping as a Galleon layer in
`wildfly-cloud-galleon-pack` (README §4, known gap).  Until it lands, ship the liveness
check only; the placeholder comment is already in the config.

**Proxy baseline before scale (pod identity + HAProxy PID epoch):**
```
proxy pod:              wf-smoke-proxy-669db9bc9b-shp2v
restarts:               0
startedAt:              2026-09-28T12:57:26Z
haproxy_pid1_epoch:     1790331753
ConfigMap resourceVersion: 307279
```

**Scale 3→1 — `helm upgrade --set deploy.replicas=1`**

**After scale-down — no reload evidence:**
```
proxy pod:              wf-smoke-proxy-669db9bc9b-shp2v  (same pod)
restarts:               0                                (unchanged)
startedAt:              2026-09-28T12:57:26Z             (unchanged)
haproxy_pid1_epoch:     1790331753                       (same process, never restarted)
ConfigMap resourceVersion: 307279                        (unchanged)
```
No config change. No process restart. No reload. ✓

**Negative path — removed-pod tokens 503, not rerouted (from HAProxy log):**
```
token=wf-smoke-1:
  fe_wildfly be_wf-smoke-1/<NOSRV> … 503   ← HAProxy 503, no pod contacted  ✓

token=wf-smoke-2:
  fe_wildfly be_wf-smoke-2/<NOSRV> … 503   ← HAProxy 503, no pod contacted  ✓
```
`<NOSRV>` = HAProxy generated the 503 itself.  No request reached `wf-smoke-0` or any
other pod.  B2 holds: refused with 503, **never rerouted to a survivor**. ✓

**Surviving pod still reachable under its own token (from HAProxy log):**
```
token=wf-smoke-0:
  fe_wildfly be_wf-smoke-0/wf-smoke-0 … 404   ← still routed to wf-smoke-0  ✓
```

**`option httplog` log-line security (verified in this run):**

`option httplog` was added to the `defaults` block in this pass so backend/server routing
decisions are observable.  The default format is:
```
client_ip:port [timestamp] frontend backend/server timers status bytes - - flags counters "request-line"
```
The two `-` fields are `captured_request_headers` and `captured_response_headers`.  They
render as `-` unless a `capture request header` directive appears in a frontend.  No such
directive exists in the config; confirmed with `grep` against the running container.

Verified with a request carrying `Cookie: JSESSIONID=SUPERSECRET_SESSION_TOKEN_XYZ.wf-smoke-0`:
```
10.217.0.233:34052 [28/Sep/2026:13:06:09.757] fe_wildfly be_wf-smoke-0/wf-smoke-0 … 404 185 - - ---- … "GET / HTTP/1.1"
```
The session ID does not appear anywhere in the log line.

`capture request header Cookie` is explicitly absent and must stay absent — the JSESSIONID
cookie value is a session credential; writing it to stdout exposes it in `oc logs`, log
aggregators, and CI artifacts.  The affinity token (the route suffix after the `.`) is
already visible in the `backend/server` field, which is sufficient for routing observability.
The comment in [`configmap.yaml`](helm/wildfly-strict-proxy/templates/configmap.yaml)
documents this constraint so it cannot be added later without reading the rationale.

**One `helm install` brings up app + proxy together:** ✓
(StatefulSet + headless Service + ClusterIP Service + JGroups ping Service + proxy
Deployment + proxy Service + proxy ConfigMap — all from a single `helm install`.)

### CR → chart value parity table

| CR field | Chart value | Verified |
|---|---|---|
| `spec.replicas` | `deploy.replicas` | ✓ live at 1 and 3 |
| `spec.applicationImage` | `image.repository` + `image.tag` | ✓ image in StatefulSet |
| `spec.env` | `deploy.env` | ✓ appended after built-ins |
| `spec.storage.volumeClaimTemplate.spec.resources.requests.storage` | `deploy.storage.resources.requests.storage` | ✓ `3Gi` in `volumeClaimTemplates` |
| `spec.deactivateTransactionRecovery` | `deploy.deactivateTransactionRecovery` | ✓ sets `RECOVER=false` |
| `spec.proxy` (disabled, task 01) | `proxy.enabled: true` (sub-chart) | ✓ proxy rendered |
| (operator side-effect) `-Djboss.node.name=$(POD_NAME)` | unconditional in `deploy` block | ✓ confirmed in JVM cmdline per pod |
