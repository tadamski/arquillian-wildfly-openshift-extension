# Strict proxy validation — is it required, and for what?

`/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/` answers one question with evidence instead of argument:

> **How much does strict routing actually buy, and is any part of it required for *correctness*
> rather than availability?**

Three numbered tasks in `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/`. Run them in order. Each ends with a `## Result` appended to its own file.
Update the board in §4 of `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md` as you go. **Nothing here fixes anything** — this is measurement. If you
find a defect, record it and keep measuring.

---

## 1. Why this exists

The architecture (WFLY-22192) says transactional invocations must be routed strictly: to the exact
pod the affinity token names, or refused with 503, never to a substitute. A dedicated HAProxy tier
with a hand-built configuration enforces that.

Two things have since cast doubt on how much of that is load-bearing:

**(a) The server already refuses misroutes by itself.** `wildfly-http-client` sends an explicit
`StrictStickinessHost: <podname>` header; `ServerHandlers` compares it against the server's own
`jboss.node.name` and **returns without executing** on a mismatch. That check is timing-independent
and owes nothing to the proxy. If it covers every case, the proxy provides *availability*, not
*correctness*.

**(b) Real load balancers are not round-robin.** We have been reasoning as if the alternative to
strict routing is pure round-robin, which would misroute ~(N−1)/N of requests. But most cloud load
balancers do **cookie stickiness**, and our cookie is `JSESSIONID=<sessionid>.<podname>` — minted
through that same load balancer, against that pod. Its stick table therefore maps the session to
the right backend *by construction*. A best-effort sticky LB should mostly work. It breaks on LB
restart, a second LB replica that never saw the cookie, rebalance, table eviction, or
redispatch-on-error.

The clustering team's position (WFLY-22252) is that a generic, dumb proxy plus server-side
correction is the more portable design, and that a customer's proxy tier is usually shared and
cannot carry our EJB-specific configuration. That argument is strong **if** strict routing turns
out to buy little.

So: measure it.

---

## 2. The only distinction that matters

A test failing is not the finding. **A request being *served* by the wrong pod is the finding.**

Classify every anomaly into exactly one of these:

| Outcome | Meaning | Verdict |
|---|---|---|
| Served by the pod the token names | correct | ✅ |
| **503 from the proxy** | proxy refused — strict routing working | ✅ safe |
| **`StrictStickinessResult: failed`** | server refused — the in-server check working | ✅ safe |
| Test fails on a timeout | unpleasant, not a correctness breach | ⚠️ availability |
| **Served by a pod other than the one the token names** | **B2 violation — silent corruption** | ❌ **the finding** |

If the final row never occurs without the strict proxy, strict routing is an **availability**
mechanism and the design decision becomes economics. If it occurs even once, strict routing is
**correctness-critical** and the discussion is over.

### Where the unsafe window can exist

The in-server check only fires when the client actually sent `StrictStickinessHost`. It does not
send it in two known situations:

- the **first call of a transaction**, before a pin is established (deliberate — the client pins to
  whoever answers)
- **hint mode** for an SFSB, where weak affinity is `NodeAffinity` rather than `URIAffinity`

Those two are where an unsafe delivery could hide. Design the measurement to catch them: for
requests with no token, the HAProxy log cannot tell you anything, so the **test's own assertions**
are the detector.

---

## 3. Detection method

Two independent sources, and you need both:

1. **HAProxy log** — with `option httplog` the `backend/server` field names the pod chosen. If a
   request carried a token and `backend/server` names a different pod **and** the response was not
   a 503, that is an unsafe delivery.
2. **Test assertions** — several tests assert which pod served them
   (`TransactionAffinityStatefulTestCase`, `ObfuscatedRouteTestCase`, the routing package). For
   token-less requests these are the only detector.

Note for whoever reads the logs: `<NOSRV>` in the `backend/server` field means HAProxy selected no
server at all and synthesised the 503 before any connection attempt. That is the *safe* refusal and
should be counted as such.

---

## 4. Board

| # | Task | Status | Result |
|---|---|---|---|
| 01 | Add selectable proxy modes (strict / sticky / roundrobin) | **done** | see `## Result` below |
| 02 | Run the suite in all three modes and classify every anomaly | not started | |
| 03 | Subordinate recovery — does it need exact-pod *delivery*? | not started | |

**Verdict (fill in when 02 and 03 are done):**

- Strict routing is required for correctness: YES / NO — evidence:
- Unsafe deliveries observed without strict routing: count, per mode:
- Tests that require strict routing to pass at all:

---

## 5. Rules

- **Do not fix anything.** Record and continue. A defect found here is a finding, not a work item.
- **Do not modify test code** (`/home/tomek/workspace/wildfly-cloud-ejb-conformance/src/test/java/**`). The suite is the measuring instrument; adjusting
  it invalidates the measurement. If a test seems to need changing, stop and report.
- **Do not run Maven jobs concurrently** — overlapping runs overwrite `target/surefire-reports/`
  and we have already lost evidence that way.
- **A full suite run is over an hour. Do not run it for statistics.** Task `02` is staged so the
  cheap phase may make the expensive one unnecessary: a direct HTTP probe first (~10 min), then a
  targeted subset of affinity-sensitive tests (~30 min), and a full run only if those find
  something. The `strict` baseline already exists from gate `06` — do not re-measure it.
- Known-unstable tests are listed in `/home/tomek/workspace/wildfly-cloud-ejb-conformance/queue/README.md` §6. Check a failure against that list
  before treating it as a finding.
- The executed-test count is **106** — two surefire executions, 93 then 13. The last block printed
  is not the total.

---

## Result — task 01

### Files changed

| File | Change |
|---|---|
| `helm/wildfly-strict-proxy/values.yaml` | Added `mode: strict` (default) |
| `helm/wildfly-strict-proxy/templates/configmap.yaml` | Branched on `mode`; strict arm is the original template verbatim |
| `helm/wildfly-app/values.yaml` | Forwarded `mode: strict` to sub-chart |
| `pom.xml` | Added `proxy-mode-strict`, `proxy-mode-sticky`, `proxy-mode-roundrobin` profiles |
| `CloudWildFlyContainer.java` | `deployProxy()` reads `wildfly.proxy.mode`, passes `--set mode=<value>` to Helm |
| `HelmProvisioner.java` | `writeValues()` reads `wildfly.proxy.mode`, sets `wildfly-strict-proxy.mode` in generated values |

### Strict-mode diff (must be empty)

```
$ helm template test-release helm/wildfly-strict-proxy \
    --set deploymentName=service \
    --set namespace=wildfly-testsuite \
  > after.yaml
$ diff strict-baseline.yaml after.yaml
(empty)
```

**Diff is empty.** `mode=strict` (default) produces byte-identical output to the pre-mode chart.

### Rendered config — mode=sticky

```haproxy
# haproxy.cfg — Sticky (cookie-based) proxy for service [mode=sticky]
# Generated by Helm chart wildfly-strict-proxy
# NOTE: This mode is for measurement only (proxy-validation task 02).
# Represents a typical managed cloud load balancer: round-robin for new sessions,
# cookie stickiness for established sessions, redispatch on failure.

global
    log stdout format raw local0 info
    log-tag haproxy[mode=sticky]    # self-identifying: every log line names the mode
    maxconn 4096

defaults
    mode http
    log global
    option httplog              # emit full HTTP log line including backend/server name
    option http-keep-alive
    timeout client  300s
    timeout server  300s
    timeout connect 10s
    retries 3
    option redispatch

resolvers kube
    parse-resolv-conf
    resolve_retries 3
    timeout resolve 1s
    timeout retry   1s
    hold valid    5s
    hold nx       5s
    hold obsolete 0s
    hold timeout  0s
    hold refused  0s
    accepted_payload_size 8192

frontend fe_wildfly
    bind :8080
    default_backend be_all

# Single backend — all pods, round-robin, stick on JSESSIONID cookie.
backend be_all
    balance roundrobin
    option httpchk GET /health/ready HTTP/1.0
    http-check expect status 200
    stick-table type string len 200 size 1m expire 8h
    stick on req.cook(JSESSIONID)
    server service-0 service-0.service-headless.wildfly-testsuite.svc.cluster.local:8080 check port 9990 resolvers kube check inter 1s fall 2 rise 2 init-addr none
    server service-1 service-1.service-headless.wildfly-testsuite.svc.cluster.local:8080 check port 9990 resolvers kube check inter 1s fall 2 rise 2 init-addr none
    ... (maxReplicas-1 servers, one per ordinal)
```

### Rendered config — mode=roundrobin

```haproxy
# haproxy.cfg — Plain round-robin proxy for service [mode=roundrobin]
# Generated by Helm chart wildfly-strict-proxy
# NOTE: This mode is for measurement only (proxy-validation task 02).
# Represents the worst-case / lower bound: no affinity of any kind.

global
    log stdout format raw local0 info
    log-tag haproxy[mode=roundrobin]    # self-identifying: every log line names the mode
    maxconn 4096

defaults
    mode http
    log global
    option httplog              # emit full HTTP log line including backend/server name
    option http-keep-alive
    timeout client  300s
    timeout server  300s
    timeout connect 10s
    retries 0

resolvers kube
    parse-resolv-conf
    resolve_retries 3
    timeout resolve 1s
    timeout retry   1s
    hold valid    5s
    hold nx       5s
    hold obsolete 0s
    hold timeout  0s
    hold refused  0s
    accepted_payload_size 8192

frontend fe_wildfly
    bind :8080
    default_backend be_all

# Single backend — all pods, plain round-robin, no stickiness.
backend be_all
    balance roundrobin
    option httpchk GET /health/ready HTTP/1.0
    http-check expect status 200
    server service-0 service-0.service-headless.wildfly-testsuite.svc.cluster.local:8080 check port 9990 resolvers kube check inter 1s fall 2 rise 2 init-addr none
    ... (maxReplicas-1 servers, one per ordinal)
```

### HAProxy config validation

```
$ docker run --rm --security-opt label=disable \
    -v /tmp/haproxy-strict.cfg:/tmp/haproxy.cfg:ro \
    haproxy:2.9 haproxy -c -f /tmp/haproxy.cfg
strict: VALID

$ docker run --rm --security-opt label=disable \
    -v /tmp/haproxy-sticky.cfg:/tmp/haproxy.cfg:ro \
    haproxy:2.9 haproxy -c -f /tmp/haproxy.cfg
sticky: VALID

$ docker run --rm --security-opt label=disable \
    -v /tmp/haproxy-roundrobin.cfg:/tmp/haproxy.cfg:ro \
    haproxy:2.9 haproxy -c -f /tmp/haproxy.cfg
roundrobin: VALID
```

### Smoke runs

Not executed in task 01 (build only). See task 02 for execution.

Invocation when ready:
```bash
mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=StatefulInvocationTestCase -Dwildfly.proxy.mode=strict
mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=StatefulInvocationTestCase -Dwildfly.proxy.mode=sticky
mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=StatefulInvocationTestCase -Dwildfly.proxy.mode=roundrobin
```

### Design notes

- **Strict arm is verbatim.** The `{{- if eq $mode "strict" }}` arm is the original configmap template, character-for-character. There is no shared macro or abstraction — that would risk silent drift. Verified by empty `diff`.
- **`option httplog` in all three modes.** The `backend/server` field is the primary detector for task 02; it is present in all three.
- **Health check timings unchanged.** `fall 2 inter 1s rise 2` is in all three modes. Only routing behaviour varies.
- **`retries 0` in roundrobin.** No redispatch, no retries — every failure surfaces to the client. This is the cleanest lower bound.
- **`log-tag` in non-strict modes.** HAProxy prefixes every log line (including the startup process line) with `haproxy[mode=sticky]` / `haproxy[mode=roundrobin]`. The strict mode log tag is the default `haproxy`; the Java harness logs `"Proxy chart installed for <name> [mode=strict]"` at INFO instead.
- **`git diff src/test/java/` is empty.** No test code was touched.

