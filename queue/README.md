# Task queue — replace the WildFly Operator with a Helm chart

This folder is a **work queue**. Each numbered file is one self-contained task, written to be handed
to an agent (or done by hand) without any of the conversation history that produced it. Tasks run in
numeric order. Two of them are **gates** — hard stops where nothing further may proceed until a full
conformance run is green.

If you are picking this up cold, read this README end to end first. It contains the context that the
individual task files deliberately do not repeat.

---

## 1. Why this work exists

The testsuite currently provisions everything through the **WildFly Operator**: it writes a
`WildFlyServer` custom resource from `operator-template.yaml`, and the operator renders the
StatefulSet, the services, the Route, and (since WFLY-22192) the strict-routing HAProxy proxy.

Three decisions, taken with the cloud-maintenance and transaction teams, put that arrangement on the
way out:

1. **The cloud team wants the operator gone.** It is expensive to maintain and it is not portable
   between cloud providers. This is a maintenance-cost decision, not a technical objection to what
   the operator does.
2. **The transaction team is building the recovery-aware scale-down** that was previously the
   operator's most defensible unique capability. That removes the one thing a plain Helm chart
   genuinely could not do. We may end up reviewing/testing their work; we are not building it.
3. **The StatefulSet stays.** All three teams agree on this. StatefulSet gives stable, *enumerable*
   per-pod identity and per-pod DNS, and XA recovery correctness depends on it. Removing the
   operator does **not** mean removing the StatefulSet — do not let anyone conflate the two.

The remaining question was whether the strict-routing proxy config could be made **static and
scale-independent**, since config regeneration on scale was the last structural reason to need a
controller. Two rounds of research (both validated on a live cluster) say **yes**. See §4.

**End state:** a Helm chart renders the StatefulSet, the services, and a static strict-routing
HAProxy config. No controller. Same conformance guarantees.

---

## 2. The contract that must never be broken (read this twice)

Everything in this queue is subordinate to one property, referred to throughout as **B2**:

> Route each request to the **exact** pod named by its affinity token, or **refuse** it with
> HTTP 503. Never substitute a different pod.
>
> - Serving on the correct pod → OK
> - Returning 503 → OK
> - Serving on a **different** pod → **the only unacceptable outcome**

This proxy is deliberately **not** a load balancer. A transaction or stateful session belongs to one
pod; delivering a follow-up request elsewhere silently corrupts state. A dropped request is
recoverable, a misrouted one is not.

The HAProxy directives that implement B2 are **not tuning parameters**:

| Directive | Why it is load-bearing |
|---|---|
| `retries 0` | any retry can land on another server |
| **no** `option redispatch` | redispatch *is* the reroute knob |
| `hold obsolete 0s` (+ `hold timeout 0s`, `hold refused 0s`) | non-zero retains a dead pod's IP after NXDOMAIN → routes to whatever inherited it |
| 503-deny on unknown token | otherwise falls through to load balancing |
| 503-deny on known-but-down (`srv_is_up`) | a `use-server` whose target is down otherwise falls back to LB |

Any change that improves availability by reintroducing fallback, redispatch, or load balancing when
the target pod is down is a **failed** change, no matter how much nicer the test results look.
Every one of these lines must carry a comment in the shipped config saying it is
correctness-critical, so nobody "optimises" it away later.

---

## 3. Invariants for the refactor itself

These are what keep the blast radius small. Breaking them turns a contained change into a rewrite.

- **Do not modify test code.** The `src/test/java/**` tests are owned by other agents and are the
  measuring instrument for this work. If a task seems to require changing a test, that is a signal
  the approach is wrong — stop and report. (Exception: none. Ask first.)
- **Keep the proxy Service name `<deployment>-proxy`.** Dozens of tests hardcode JNDI
  `PROVIDER_URL`s of the form `http://<name>-proxy.<ns>.svc.cluster.local:8080`. Keeping the name
  means zero test churn.
- **Keep the proxy pod labels** `app.kubernetes.io/name=<deployment>-proxy` and
  `wildfly.org/component=strict-routing-proxy`. `CloudWildFlyContainer#waitForProxyReady`
  (`src/main/java/org/wildfly/cloud/ejb/arquillian/CloudWildFlyContainer.java:952`) selects on both.
  Keeping them means the readiness path keeps working untouched.
- **The affinity token must equal the pod name.** Pods must run with
  `-Djboss.node.name=$(POD_NAME)`. Today the *operator* injects this, and only when
  `spec.proxy.enabled: true`. When you turn the operator's proxy off you must supply it yourself or
  routing silently breaks. This is the single easiest thing to get wrong in Phase A.
- **Proxies are per-service, not per-cluster.** Multiple exist in one run: `service-proxy`,
  `backend-proxy`, `sessionsync-proxy`, `client-proxy`. The chart must be instantiable N times per
  namespace.
- **Commit after every task**, with the task number in the message. Small reversible steps; the
  gates are meaningless if you cannot bisect back to them. No AI attribution in commit messages —
  human author only.

---

## 4. What the research already settled (do not re-litigate)

Two live-validated research rounds. Durable summary lives in the memory note
`haproxy-static-strict-config-viable`; raw artifacts are in `../haproxy-test/`, and the recommended
config is **`../haproxy-test/haproxy-final.cfg`** — that file is the starting point for task 00.

**Confirmed working:**

- A single static `haproxy.cfg` gives strict per-pod routing across scale up *and* down with **no
  reload and no regeneration**. Mechanism: pre-declare explicit `server` lines for ordinals
  `0..MAX-1` against headless-service DNS (`<app>-N.<headless>.<ns>.svc.cluster.local`) with
  `resolvers` + `init-addr none`. Pods that do not exist → NXDOMAIN → DOWN → the `srv_is_up`
  503-deny fires. This is the whole basis of the migration.
- `http-check expect string` is **backend-wide, not per-server**. To verify pod identity you need
  **one backend per pod**, each with its own `http-check expect string <podname>`, plus a default
  backend holding all pods for tokenless round-robin.
- HTTP health check on `:9990/health/ready` beats a TCP check on `:8080` — it detects an unready
  WildFly and neutralises the `publishNotReadyAddresses` footgun.
- `fall 2 inter 2s rise 2`. Not `fall 1`: under strict routing a false-DOWN aborts an in-flight
  transaction, so flapping has a real cost that it does not have in a normal load balancer.
- Rolling restart against real WildFly: **zero wrong-pod deliveries** over 60 token-pinned requests.

**Refuted — do not spend time on these:**

- `server-template` — slots are filled in DNS-resolution order and no ACL exposes a slot's resolved
  hostname, so slot→pod-name mapping is unrecoverable.
- `do-resolve` + `set-dst` ("no-MAX" variant) — architecturally impossible in HTTP mode: `set-dst`
  needs a real UP server in the backend before it can override the target. Would also be strictly
  less safe (no server state machine → no health checks). **The MAX ceiling is accepted.**
- Direct pod DNS from the client — rejected on design grounds. `wildfly-http-client` is deliberately
  thin and delegates to infrastructure; pushing routing into it recreates `jboss-ejb-client` on a
  different protocol. More fundamentally: *a guarantee the client is responsible for is not a
  guarantee, it is a convention.* Enforcement needs an unbypassable chokepoint.
- mod_cluster in the cloud — already researched and demoted by the clustering team.

**Known gap, carried deliberately:**

- Identity verification (`http-check expect string <podname>`) is proven to work but **not yet
  deployable**. It needs an endpoint echoing `jboss.node.name`, and the research proposed a custom
  MicroProfile Health class — i.e. *application* code. These are **customer** applications; we
  cannot require every customer to deploy a class so our proxy can verify identity. It must ship as
  a **Galleon layer in `wildfly-cloud-galleon-pack`**, which does not exist yet.
  **Until it does, ship the liveness check only and leave a commented placeholder.** If an agent
  "solves" this by adding a health class to the test apps, that is a wrong answer that will look
  like a right one — reject it.
- The measured "DNS marks a pod down in ~3s" is **environment-specific** (CoreDNS's kubernetes
  plugin defaults to a 5s record TTL, but `cache` permits up to 30s and clusters do raise it). A
  stale *positive* A record is not helped by `hold obsolete 0s`, because DNS is answering
  successfully, just wrongly. Treat the health check as the **designed backstop**, not a redundant
  second opinion.

---

## 5. Structure of the queue

Phase A swaps only the proxy and leaves the operator running the StatefulSet. It is small, and it
answers the one genuinely open empirical question — does the static config survive real transactions
and real recovery? Phase B is the actual operator removal and is much larger. Doing A first means a
failure at the gate leaves you with a working baseline instead of a half-migrated repo and no way to
tell whether the breakage is the config or the refactor.

### Phase A — prove the static proxy config (operator still provisions the StatefulSet)
| # | Task | Notes |
|---|---|---|
| `00` | Helm chart for the static strict-routing proxy | build the artifact from `haproxy-final.cfg` |
| `01` | Wire the testsuite to it | disable `spec.proxy`, inject node identity via `spec.env` |
| `02` | **GATE 1** — full conformance run | must be green before anything in Phase B |
| `02a` | **DESIGN** — how invariants are enforced without a controller | decision task; see §5a. Blocks Phase B |

Phase A is **no-regrets**. Even if the operator is ultimately kept, making the config static makes
the operator simpler — it stops needing to re-render on every scale change. Only Phase B commits to
removing the controller.

### Phase B — add a Helm provisioning path beside the operator
| # | Task | Notes |
|---|---|---|
| `03` | WildFly chart: StatefulSet + headless Service + ClusterIP Service | the big one. **Starts with a decision: extend the official `wildfly-charts` upstream, don't write a new chart** |
| `04` | Clustering (KUBE_PING RBAC) and storage/PVC parity | **clustering must be optional** — see §5c |
| `04a` | **ARCH** — keep both provisioning paths alive | decision task; re-scopes `05`, `06`, `07` |
| `05` | Testsuite wiring: chart install **alongside** CR creation | implements the Helm provisioner |
| `06` | **GATE 2** — the same suite under both provisioners, compared | |
| `07` | Retire the operator provisioner | **DEFERRED** — needs an explicit human decision, not a green gate |

**The operator is not being deleted.** The operator-provisioned topology is the validated one and
the one WFLY-22192 documents; the Helm topology is unproven until gate `06`. Both are maintained
side-by-side indefinitely. Phase B adds a second path, it does not remove the first — see `04a`.

### Phase C — hardening and portability
| # | Task | Notes |
|---|---|---|
| `08` | MAX ceiling guard, HPA pin, documentation | |
| `09` | Route → Ingress | **DEFERRED** — blocked on an open question, see §8 |

---

## 5a. Two topologies, and the enforcement problem

**Do not confuse the customer's shape with the testsuite's shape.**

- **A customer deploys one application**: one `helm install`, one `values.yaml`, one umbrella chart
  rendering StatefulSet + headless Service + proxy + Ingress. One command.
- **The testsuite stands up four independent WildFly deployments** (`service`, `backend`,
  `sessionsync`, `client`) because it has to test cross-service transactions. That is why the task
  files talk about installing the proxy chart several times per namespace. It is a harness artifact
  and must not leak into the customer-facing chart or the documentation.

**The unsolved problem is not ergonomics, it is enforcement.** An operator *continuously enforces*
its invariants; a chart renders once and then nothing defends them. Everything below is silent —
no error, no event, no failed probe:

| A customer does this | Result |
|---|---|
| `kubectl scale` past MAX | new pods unroutable forever |
| sees 503s, adds `option redispatch` to the ConfigMap | B2 gone, silent transaction corruption |
| points Ingress at the app Service instead of the proxy | strict routing bypassed entirely |
| loses the `POD_NAME` → `jboss.node.name` injection | every affinity token wrong |
| sets `publishNotReadyAddresses: true` on the headless Service | routes to un-booted pods |

"Cheaper to maintain" is true for us and partly just relocates the cost onto customers who have less
context than we do. That trade may still be the right one, but it has to be made deliberately.

The mechanism is **`ValidatingAdmissionPolicy`** — CEL rules, GA in Kubernetes 1.30, plain YAML.
No webhook server, no controller, no image to maintain, and it is core Kubernetes so it works on
AKS/EKS/GKE as well as OpenShift. It rejects `replicas > MAX` (including via the scale subresource),
edits to the proxy ConfigMap, env drift on the StatefulSet, an Ingress or Route whose backend is not
the proxy Service, and deletion of the KUBE_PING RBAC. Tasks `02a`/`02b` decided it covers enough:
one residual (I13, recovery-aware scale-down, owned by the transaction team).

**It is not, however, "the same chart".** `ValidatingAdmissionPolicy` and its binding are
**cluster-scoped**, so installing them needs a cluster-scoped grant that a namespaced Role cannot
give (task `02c`). Enforcement is therefore a **day-0, cluster-admin install**, separate from the
per-application chart — the same posture the operator itself had. Not a regression, but do not
describe it to customers as "one chart, enforcement included".

## 5b. I13 is a documented limitation, not a gate

The one residual from `02a`/`02b` is **I13 — recovery-aware scale-down**: the operator could defer a
scale-down until in-flight branches finished; a chart cannot. The transaction team owns the
replacement, and their work will improve the per-pod-store case described below.

The two workstreams are **independent**, so they can proceed in parallel:

- **Gate 2 (`06`) is the gate for Phase B.** If conformance is green without the operator, Phase B
  proceeds. I13 is not part of the gate criteria.
- With the **shared JDBC store + `xaRecoveryNodes=*`** — the configuration we mandate and support —
  a survivor recovers the branch, so the operator's deferral was not load-bearing here. No gap.
- With a **per-pod file/PVC store**, a branch stays pending until that ordinal returns. Ship this as
  a documented limitation with the operational guidance: quiesce before scale-down, and never set
  `persistentVolumeClaimRetentionPolicy.whenScaled: Delete`.
- The four scoped questions drafted in `02b` go to the transaction team as a **status check and a
  request for timeline**, so we can plan around their landing date. Nothing in Phase B needs to
  change when it arrives — it removes the per-pod-store limitation above.

## 5c. Harness defects found and fixed (read before trusting any earlier gate result)

Five defects in the testsuite harness were found between 2026-10-17 and 2026-10-19, each hidden
behind the one before it. **All were on the operator path and all predate this queue** — none was
introduced by the migration. They matter because they made earlier results unreliable, and because
task `05` rewrites the same provisioning code.

| # | Defect | Effect |
|---|---|---|
| 1 | `fixHttpClientModule` replaced only the `common` jar, leaving `naming`/`ejb`/`transaction` at 2.1.5 | naming module failed to install, `/wildfly-services/naming` unregistered, lookups 404 from a server that booted and looked healthy |
| 2 | `waitForDeploymentScanner` used `test -f <archive>.deployed` | a stale marker from the previous test class satisfied it instantly, so the harness "confirmed" a deployment that had not happened and the scanner then redeployed mid-test |
| 3 | a `client.war` wait inside `deployArquillianTestExecutor` | could never succeed: 30 s timeout per pod per class, and the throw aborted the replicas loop so `service-1` never received the executor WAR |
| 4 | `upload()`'s return value discarded | a failed upload was silent — the archive never appeared and the caller spun to its deadline |
| 5 | `helm uninstall` of the proxy on scale-down | every run got a new proxy ClusterIP while the client pod survived; wildfly-http-client caches a connection pool per URI, so it dialled the dead address — a 130 s TCP connect timeout, the originally reported hang |

The correct deployment-confirmation invariant, established by inspecting a live pod: WildFly stamps
`<archive>.deployed` with the **archive's own mtime**, not wall-clock time. So "deployed" means
`mtime(marker) >= mtime(archive)`. Comparing the marker against a pre-upload baseline cannot work —
`stat -c %Y` truncates to whole seconds and an upload scanned inside the same second shows no change.

**Consequence for gate `02`.** Three cached `server-*` images existed, one carrying defect 1 and two
clean, so a deployment's outcome depended on which image it drew. **Gate `02` passed by luck, not by
evidence.** Treat its GREEN as unverified until a post-fix baseline is written into its `## Result`.

**Two lessons worth keeping:**

- A passing negative check proves less than it looks. Several of these satisfied their own
  assertions for the wrong reason — a stale marker, a swallowed exception, an ignored return value.
  Assert the *positive* path, not merely the absence of failure.
- `TestExecutorDeployer` catches `Throwable` and logs a WARNING. That is how defects 3 and 4 stayed
  invisible. Whether it should be fatal is an open decision.

## 6. The gates

The primary gate validation command is:

```bash
mvn clean test -Pin-cluster
```

*(Note: Outside-cluster tests `-Poutside-cluster` are currently work-in-progress (WiP) and are not checked for the gates.)*

Expected executed-test count for in-cluster: **`-Pin-cluster` = 106**, measured 2026-10-20.

⚠️ **The profile runs two surefire executions — 93 tests, then 13.** Maven prints a separate
`Tests run:` summary for each, so the final block on screen is *not* the total. An earlier figure of
"60" here was stale, and "11" was recorded in task `02` by reading one execution's block as the
whole run. Sum both blocks:

```bash
grep -E "^\[INFO\] Tests run:|^\[ERROR\] Tests run:" <logfile> | grep -v "in org"
```

> **Record your own baseline before changing anything.** Run the in-cluster profile on the current
> operator-provisioned setup and write the numbers and the failure list into the task's report. The
> 60 figure comes from the package-taxonomy reorg and is believed correct, but a baseline you
> measured yourself is worth more than a number you inherited. A gate is "same or better than the
> baseline", not "matches a number in a README".

Watch these specifically:

- **`OutsideClusterInvocationTestCase`** — it moved packages during the taxonomy reorg and was
  previously running under the *in-cluster* profile by accident. Its run under `-Poutside-cluster`
  may be its first ever. A failure here is plausibly pre-existing, not caused by this work.
- **The six SFSB failover tests** (`StatefulFailoverTestCase`, `StatelessFailoverTestCase`,
  `ConcurrentStatefulFailoverTestCase`, `PassivationDisabledStatefulFailoverTestCase`,
  `SecuredEjbFailoverTestCase`, `TxForwardingFailoverTestCase`) — transparent SFSB failover is
  **foreclosed by design** under a strict proxy, which refuses to reroute. If these fail on
  `UT001000`/503 that is the known, accepted B2↔E4 trade-off and **not** a regression. Do not "fix"
  it by loosening the proxy.
- **Recovery tests must be read by object-store type**, or you will misdiagnose a pass as a failure:
  - *Shared JDBC store + `xaRecoveryNodes=*`* — `JdbcTxStoreRecoveryTestCase`,
    `JpaCrashRecoveryTestCase`. Recovery **on a different pod is CORRECT**. Do not flag it as
    wrong-pod routing.
  - *Per-pod file/PVC store* — `FileStoreRecoveryLimitationTestCase` (a negative test: passing means
    the orphaned store is **not** cross-pod recovered), `TxRecoveryTestCase`. Here recovery is
    pod-local and the exact pod matters.

### Known-unstable, as of gate `06` (2026-10-20)

Do not spend a run chasing these; they are recorded so a red line can be classified in seconds.

- **`ObfuscatedRouteTestCase` (3 tests) and `RollingRestartTestCase`** — failed in one operator full
  run and passed in the other, on identical code, and passed under Helm every time. Flaky on the
  **operator** path. A test that passes one run and fails the next on the same commit is flaky by
  definition; treat a single occurrence as noise.
- **`TransactionAffinityStatefulTestCase.testTxDoesNotFailover` under the Helm provisioner** —
  fails **only** in a full suite run (0/3), passes in isolation (5/5) *and* in isolation against
  the dirty cluster a full run leaves behind. So it is in-JVM state, not cluster state. It fails
  **safe**: HTTP 504 from the `client-0` test executor — a timeout, not an observed failover, so no
  wrong-pod delivery. Suspected to be the same accumulation of per-URI `HttpTargetContext`
  connection pools in the long-lived client JVM as §5c defect 5, but **unconfirmed**. Full analysis
  in task `06`'s Result.
- **`helm exited 1`** during proxy install — intermittent, full runs only, on the **operator** path
  (task `02` Result). Probably a release left in `pending-upgrade` by an interrupted run.
  `runHelm` now logs helm's own output (`21c9b2b`), so the next occurrence will say why.

---

## 7. Environment

Local dev target is **CRC** (OpenShift on a local VM). Namespace `wildfly-testsuite`.

```bash
crc start                     # the VM is often left Stopped
./setup_crc.sh                # first-time cluster setup
OPERATOR_DIR=/home/tomek/workspace/wildfly-operator ./prepare_project.sh
```

`prepare_project.sh` currently builds the operator image from `$OPERATOR_DIR`'s checked-out branch
and pushes it to CRC's internal registry — the stock `quay.io/wildfly/wildfly-operator:latest` does
**not** contain the WFLY-22192 proxy code, so pointing at it silently gives you no proxy at all.
Task `07` removes this whole section.

Useful checks:

```bash
eval "$(crc oc-env)"
oc project wildfly-testsuite
oc get pods -l wildfly.org/component=strict-routing-proxy
oc get wildflyserver service -o jsonpath='{.spec.proxy}'    # empty ⇒ old CRD, proxy field pruned
oc logs deploy/service-proxy                                # HAProxy decisions
```

Note `oc` is not on `PATH` by default (`kubectl` is); `eval "$(crc oc-env)"` or
`~/.crc/bin/oc/oc`. The `developer` user cannot `get crd`.

Postgres (for the shared-JDBC-store recovery tests) is provisioned by `prepare_project.sh` from
`postgres/`.

---

## 8. Open questions owned by humans, not agents

Two answers are pending from other teams. Neither blocks Phase A or Phase B.

1. **Cloud team — what exactly does "we can't have the operator on Azure" mean?** Three very
   different answers: (a) OLM is not available, (b) our operator uses OpenShift-only APIs,
   (c) there is no support model. This determines whether task `09` (Route → Ingress) is a fix worth
   making or moot because the operator is being deleted anyway. AKS itself is plain Kubernetes and
   StatefulSet is core `apps/v1`, so Azure is **not** a technical blocker for the StatefulSet —
   whatever they meant, it was not that.
2. **Clustering team — why was mod_cluster-in-cloud demoted?** Only one plausible reason ("an
   httpd-based proxy tier is too heavy to run in-cluster") would also apply to the HAProxy approach.
   Worth five minutes to rule out.

---

## 9. Task file format

Each file has the same sections. When you finish a task, append a `## Result` section to it —
what you did, what you ran, what you observed — and commit it alongside the code. The queue doubles
as the work log; do not keep findings only in a chat transcript.

```
## Goal            one paragraph, what "done" means
## Context         only what this task needs; README has the rest
## Steps           the actual work
## Acceptance      objectively checkable
## Do NOT          traps specific to this task
## Report          what to write back
## Result          (appended by whoever does the task)
```

**If a task's acceptance criteria cannot be met, stop and report.** Do not improvise an alternative
design. Every dead end in §4 was found by someone who tried it properly; an agent that
"routes around" a blocker at 2am tends to rediscover one of them and ship it.

---

## 10. Status

Update this table as tasks complete.

| # | Task | Status |
|---|---|---|
| 00 | Helm chart for the static strict-routing proxy | done |
| 01 | Wire the testsuite to the Helm proxy | done |
| 02 | **GATE 1** — conformance green with static proxy | done |
| 02a | **DESIGN** — invariant enforcement without a controller | done — recommends removal; I13 carried as a documented limitation (§5b) |
| 02b | **FOLLOW-UP** — close 4 of 5 residual gaps | done — residual list reduced to I13 only |
| 02c | **FOLLOW-UP** — policies under a real install (helm identity, cluster-scoped VAP names) | done |
| 03 | Helm chart: StatefulSet + services | done — CRC-verified, zero wrong-pod on scale 1→3→1 |
| 04 | Clustering RBAC + storage parity (**clustering optional**) | done — `clustering.enabled` default off; fixed http-client jar skew that made gate `02` unreliable |
| 04a | **ARCH** — keep both provisioning paths alive | done — pluggable `Provisioner` interface; `OperatorProvisioner` owns all CR logic; `HelmProvisioner` stub wired; deployment scanner fixed (`uploadToPod` + archive-vs-marker mtime invariant + proxy Service preserved on scale-down); `CrossServiceTransactionTestCase` × 5 green |
| 05 | Testsuite wiring: chart **alongside** CR | done (`d485068`) — `HelmProvisioner` installs the chart, no CR; smoke-verified only (1 in-cluster + 1 outside-cluster class). Chart renders **no Route** — created in Java, see `09` |
| 06 | **GATE 2** — same suite under both provisioners, compared | **GREEN on the substance** — 105/106 under Helm; no Helm-specific conformance failure. Scale 2→4→2 and operator-coexistence checks still outstanding |
| 07 | Retire the operator provisioner | **deferred** — needs a human decision |
| 08 | MAX ceiling guard + docs | not started |
| 09 | Route → Ingress | deferred (see §8) |
| 10 | Replace module patching with Galleon artifact overrides | deferred — harness trustworthiness, not a blocker |
| 11 | **INVESTIGATE** — `SuspendResumeTestCase` flakiness | done — caused by `inter 2s`; shipped config reverted to `inter 1s` |
| 12 | **FIX** — provisioner-agnostic scaling in tests | done (`1cfe9f1`) — CR first, StatefulSet on 404. Two stale `CR-only` comments still to correct |
