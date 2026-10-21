# 01 — Add selectable proxy modes

> Read `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-validation/README.md` first. Build only; no measurement yet.

## Goal

Make the proxy configuration selectable at test time between three modes, so the same 106-test
suite can be run against each without touching test code:

| Mode | Behaviour | Represents |
|---|---|---|
| `strict` | current behaviour — exact pod or 503 | what we ship today |
| `sticky` | cookie-based stickiness, round-robin for new sessions, **redispatch on failure** | a typical managed cloud load balancer |
| `roundrobin` | plain round-robin, no stickiness at all | the worst case / lower bound |

`strict` must remain the default so nothing else changes.

## Context

The strict configuration lives in `/home/tomek/workspace/wildfly-cloud-ejb-conformance/helm/wildfly-strict-proxy/templates/configmap.yaml`. The
old pre-WFLY-22192 configuration is still in the repo at `/home/tomek/workspace/wildfly-cloud-ejb-conformance/proxy-template.yaml` and is close to
what `sticky` should be:

```
backend server
  balance roundrobin
  option redispatch
  retries 3
  stick on cookie(JSESSIONID)
  default-server inter 1s fall 2 rise 2 check
```

Do not copy it blindly — it predates the current Service and DNS layout. Use it as a reference for
the *directives*, not the topology.

## Steps

1. Add a `mode` value to the proxy chart (`strict` | `sticky` | `roundrobin`, default `strict`) and
   branch the ConfigMap template on it.

2. **`strict` must render byte-identical output to today.** Verify with `helm template` before and
   after: the diff must be empty when `mode=strict`. This is the control; if it drifts, every
   comparison afterwards is worthless.

3. `sticky`: one backend holding all pods, `balance roundrobin`, `stick on cookie(JSESSIONID)`,
   `option redispatch`, `retries 3`. Deliberately include redispatch — it is what real LBs do and
   it is the behaviour most likely to produce an unsafe delivery.

4. `roundrobin`: one backend, `balance roundrobin`, no stick table, no affinity of any kind.

5. **Keep `option httplog` in all three modes.** The `backend/server` field is the primary
   detector for task `02`; without it the measurement cannot be made.

6. Keep the health check (`check port 9990 ... inter 1s fall 2 rise 2`) in all three modes, so the
   only variable is routing. Do not change the check timings — `fall 2` is correctness-critical and
   `inter 1s` was set deliberately (see `/home/tomek/workspace/wildfly-cloud-ejb-conformance/queue/11-INVESTIGATE-suspendresume-flakiness.md`).

7. Plumb the mode through to the test run: a system property (`-Dwildfly.proxy.mode=sticky`) and a
   Maven profile, mirroring how `wildfly.provisioner` already works in
   `CloudWildFlyContainer.createProvisioner()` (`/home/tomek/workspace/wildfly-cloud-ejb-conformance/src/main/java/org/wildfly/cloud/ejb/arquillian/CloudWildFlyContainer.java`) and the `provisioner-*` profiles in `/home/tomek/workspace/wildfly-cloud-ejb-conformance/pom.xml`.

8. Log the active mode once at startup, at INFO. Every log in task `02` must be self-identifying.

## Acceptance

- `helm template` with `mode=strict` is byte-identical to the current output. Show the empty diff.
- All three modes render valid HAProxy config — prove it with `haproxy -c -f <rendered>` or by the
  proxy pod reaching Ready.
- One smoke test passes in each mode:
  ```bash
  mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=StatefulInvocationTestCase -Dwildfly.proxy.mode=strict
  mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=StatefulInvocationTestCase -Dwildfly.proxy.mode=sticky
  mvn clean test -Pin-cluster -Pprovisioner-helm -Dtest=StatefulInvocationTestCase -Dwildfly.proxy.mode=roundrobin
  ```
  They do **not** all have to pass — `roundrobin` may legitimately fail. What must be true is that
  each mode deploys, the proxy becomes Ready, and the log names the mode.
- `git diff /home/tomek/workspace/wildfly-cloud-ejb-conformance/src/test/java/` is empty.

## Do NOT

- Change the `strict` output in any way, including whitespace.
- Omit `option httplog` from the non-strict modes to "keep them realistic" — we need the evidence
  more than the realism.
- Change health-check timings.
- Modify test code.

## Report

Append a `## Result`: the empty strict diff, the rendered config for each mode, the three smoke
runs with the mode line quoted from each log, and anything surprising about how a mode behaved.
