# EJB-over-HTTP routing in the cloud — brief for the clustering discussion

Audience: the clustering team (WFLY-22252). Purpose: shared understanding of what the EJB side
does today, why, and what it would take to replace it with server-side auto-correction.

**Position in one paragraph.** Their three arguments are largely right: cheap clustering as a
WildFly default is defensible; a customer's proxy tier is usually generic and cannot carry our
EJB-specific configuration; and dumb-proxy compatibility is the correct portability goal. All three
are arguments about *web sessions*, where a session's owner is computable from a hash. A
transaction's owner is not computable — it is where the transaction began. That single fact is the
whole of the disagreement, and it is a scoping question rather than a design dispute.

---

## 1. What the operator does today

The testsuite (and the documented customer recipe) provisions through the WildFly Operator. It
takes a `WildFlyServer` custom resource and produces:

| Responsibility | Detail |
|---|---|
| **Topology** | StatefulSet, headless Service, ClusterIP Service, OpenShift Route |
| **Pod identity** | injects `-Djboss.node.name=$(POD_NAME)` so Narayana's node identifier is stable, unique and equal to the pod name |
| **Cluster discovery** | provisions the least-privilege RBAC (`Role`/`RoleBinding` for pods and endpoints) that KUBE_PING needs, when the server is clustered |
| **Strict-routing proxy** | generates the HAProxy configuration, **and regenerates it as pods come and go** |
| **Recovery-aware scale-down** | defers a scale-down until in-flight transaction branches have completed |

**Why it is being removed:** maintenance cost and cloud portability, not a technical objection. An
operator is an OpenShift/OLM-shaped artifact; a Helm chart runs anywhere.

**What is genuinely lost by removing it.** Only the last two rows. Everything else is static YAML a
chart renders just as well.

- Config regeneration — solved. Research proved a *static, scale-independent* proxy config (§2).
- Recovery-aware scale-down — a chart cannot defer a topology change. The transaction team owns the
  replacement. We carry it as a documented limitation, scoped by object-store type: with a shared
  JDBC store and `xaRecoveryNodes=*` any surviving pod recovers the branch, so there is no gap; with
  a per-pod file/PVC store a branch is pending until that ordinal returns.

---

## 2. The strict proxy

### Why it exists

A transactional EJB invocation must reach **the exact node that holds the transaction**. Not a
replica of it — that node. Transaction state lives in that server's Narayana transaction manager;
it is not in a cache and it is not replicated.

The general principle is broader than transactions, and it is worth stating in these terms because
it is what actually decides whether affinity is needed:

> **The axis is single-invocation versus multi-invocation, not local versus XA.**
> Any interaction whose server-side state outlives one request needs affinity. A client-demarcated
> *local* transaction spanning three calls breaks in exactly the same way an XA one does.

### What actually breaks on a misroute

Not one failure mode — several, with different symptoms, which is partly why this is hard to
discuss crisply:

| Case | What happens on a misroute | Recoverable? |
|---|---|---|
| **Multi-call transaction** | the receiving node has no branch for this Xid; it may import the transaction a second time, producing two subordinates for one global transaction with the EJB work split across them | no — silent inconsistency |
| **Stateful session bean** (local cache) | the bean does not exist on that node → `NoSuchEJBException` | yes, loudly |
| **Stateful session bean** (distributed cache) | the call is served against a replica, so conversational state may be stale or concurrently mutated | no — silent |
| **Subordinate recovery callback** | the pod that prepared the branch never receives the callback; the branch stays in-doubt | no — needs manual DBA recovery |
| **Any of the above, with our client** | server compares `StrictStickinessHost` to its own `jboss.node.name` and **refuses** rather than executing | yes — fails clean |

That last row is the safety net: WildFly's own wrong-node check. It is timing-independent and does
not depend on the proxy at all — which is why **correctness does not rest on the proxy**. See
"second line of defence" below.

**A note on `WFTXN0031`.** WFLY-22192's B2 cites "commit not allowed on imported transaction" as
the misroute symptom. On reading the code, that message is thrown by `LocalTransaction.commit()`
guarded by `isImported()` — i.e. "this transaction has a remote coordinator, you may not drive its
2PC here." That is principally the **D3 constraint** (an outside-cluster client cannot act as
coordinator), and only indirectly a misroute symptom. Treat the precise error code as *to be
confirmed with the transaction team* rather than asserted; the failure modes in the table above do
not depend on which code surfaces. (Question 11.)

This is the distinction that matters for the whole discussion:

| | Web session | EJB transaction |
|---|---|---|
| Where the state is | distributed cache | one node's transaction manager |
| How you find the owner | `hash(sessionId)` → owner | you cannot compute it; it is where it began |
| If the owner moves | re-point, cache has the data | it cannot move |
| A misroute is | inefficient — fetch or forward | **fatal** |

A web session tolerates best-effort stickiness because replication covers a misroute. A transaction
does not.

### What "strict" means

> Route the request to the **exact** pod its affinity token names, or **refuse it with 503**.
> Never substitute a different pod.

Succeeding on the right pod is correct. Returning 503 is correct. Serving on a *different* pod is
the only unacceptable outcome — a dropped request is recoverable, a misrouted one silently corrupts.

### How it works now

The client (`wildfly-http-client`) names the target node explicitly:

```
Cookie: JSESSIONID=<sessionid>.<podname>      ← route suffix, the standard jvmRoute format
StrictStickinessHost: <podname>               ← explicit statement of intent
```

The proxy configuration is **static** — written once by the chart, never regenerated:

```haproxy
# token: prefer the header, fall back to the JSESSIONID route suffix
http-request set-var(txn.route) req.hdr(StrictStickinessHost) if { req.hdr(StrictStickinessHost) -m found }
http-request set-var(txn.route) req.cook(JSESSIONID),regsub(^[^.]*\.,) if !{ var(txn.route) -m found } ...

# one backend per pod ordinal, pre-declared 0..MAX-1 against headless-service DNS
use_backend be_app-0 if { var(txn.route) -m str app-0 }
server app-0 app-0.app-headless.ns.svc.cluster.local:8080 \
       check port 9990 resolvers kube check inter 1s fall 2 rise 2 init-addr none
```

Scaling needs no config change because every ordinal is already declared. A pod that does not exist
returns NXDOMAIN, the server goes DOWN, and the token 503s.

**Worked example — three pods, a transaction on `app-1`:**

```
1. begin tx; call #1 has no affinity yet  → proxy round-robins → lands on app-1
                                          ← response: StrictStickinessHost: app-1
2. client pins the transaction to app-1
3. call #2  → Cookie: ...app-1, StrictStickinessHost: app-1
            → proxy: use_backend be_app-1 → app-1          ✅
4. app-1 is deleted mid-transaction
5. call #3  → token app-1, DNS NXDOMAIN, server DOWN
            → proxy returns 503, does NOT send it to app-0 or app-2   ✅ transaction fails cleanly
```

Step 5 is the whole point. A load balancer with `option redispatch` would send call #3 to `app-0`,
which never prepared the branch — silent corruption instead of a clean failure.

**Second line of defence, in the server.** Even if the proxy misroutes, the receiving server
compares `StrictStickinessHost` against its own `jboss.node.name` and refuses rather than executing.
So correctness does not actually depend on the proxy — **the proxy provides availability**. Without
it, with round-robin over N pods, roughly (N−1)/N of pinned invocations are refused. Correct, and
unusable.

### Design compromises from having no operator

| Compromise | Consequence | Mitigation |
|---|---|---|
| **MAX ceiling** | ordinals are pre-declared `0..MAX-1`; scaling beyond MAX makes new pods unroutable | `ValidatingAdmissionPolicy` rejects `replicas > MAX`, including via the `statefulsets/scale` subresource |
| **No recovery-aware scale-down** | a branch may be pending until that ordinal returns | none needed with a shared JDBC store; documented limitation for per-pod stores |
| **Config is rendered once** | a chart cannot react to later `kubectl edit` | VAP policies reject edits to the proxy ConfigMap, env drift, and Ingress/Route re-targeting |
| **Proxy config is global to that proxy instance** | cannot be applied to a shared, general-purpose ingress tier | a dedicated tier for `/wildfly-services/*` — **this is their argument 2, and it is fair** |

---

## 3. What "dumb proxy + auto-correction" would need for EJB

Their model: a request lands anywhere; the receiving member works out who owns the session and
proxies to that owner. For web sessions this is nearly free, because the owner is **computable**:

```
owner = consistentHash(sessionId) → segment → primary owner
```

No lookup, no shared state, no coordination. That is where the elegance comes from.

EJB is three different cases, and they behave very differently:

### (a) Clustered, distributable SFSB — the model transfers

A distributable SFSB is backed by Infinispan via `distributable-ejb`, so its `SessionID` hashes to
a primary owner exactly like a web session. Auto-correction should work here with little change.

### (b) Any transactional invocation — the model does not transfer

```
Client begins a transaction, calls bean A → lands on app-1 → branch prepared on app-1
Call #2 arrives at app-0.
app-0 asks: who owns transaction 0x3F2A...?
```

There is no answer to compute. The transaction is not in a cache; it is in `app-1`'s transaction
manager because that is where it happened. `hash(xid)` tells you nothing — it would point at an
arbitrary member that holds nothing.

To forward, the receiving member would need a **cluster-wide transaction → node registry**:
written on every transaction begin, read on every misrouted invocation, cleaned up on completion.
That is new replicated state on the hot path, with its own consistency and lifecycle problems —
the opposite of the hash's "compute it locally for free".

And a second unanswered question: if `app-0` forwards an invocation to `app-1` mid-transaction,
**which node is the participant, and where does the branch enlist?** The web case has no analogue.

### (c) Subordinate / imported-transaction recovery — forwarding cannot help

Recovery of a subordinate branch must reach **the specific pod that prepared it**. There is no
owner to resolve and nothing to forward to; the callback has to arrive at that pod. Exact-pod
routing is the only mechanism. (Top-level recovery is different — it is store-mediated, so a shared
JDBC store with `xaRecoveryNodes=*` lets any survivor recover, and no routing is involved.)

### Summary

| Case | Owner computable? | Auto-correction viable? |
|---|---|---|
| Web session | yes | yes — this is their feature |
| Clustered distributable SFSB | yes | yes, with modest work |
| Transactional invocation | **no** | needs new cluster-wide state + an XA enlistment answer |
| Subordinate recovery callback | n/a | **no** — exact pod or nothing |

### One thing that costs them nothing and is worth asking for

The EJB client **already sends an explicit affinity signal** — the `StrictStickinessHost` header —
and the server already has the branch point: it compares that header against its own
`jboss.node.name` and refuses on mismatch. A forwarding handler would hook exactly there:

```java
if (intendedHost != null && !intendedHost.equals(actualHost)) {
    // today: refuse (503-equivalent)
    // then:  forward to intendedHost if reachable, else refuse
}
```

**No client change, no protocol change, no second code path** — the correctness contract is
unchanged and fewer requests take the failure path. If their EJB extension consumes that signal
rather than inventing a parallel one, the two approaches compose rather than compete.

---

## 4. Our constraint, stated plainly

We cannot make clustering a *requirement*, even cheap clustering:

- **XA recovery does not need a cluster** — it is store-mediated. With a shared JDBC object store
  and `xaRecoveryNodes=*`, any surviving pod recovers a dead pod's branches by reading the same
  database table. No JGroups involved.
- **Affinity and strict routing do not need a cluster** — the route is the pod's own
  `jboss.node.name`; the client holds the affinity map; the server checks its own identity.
- **SFSB failover is not spec-mandated** — the Enterprise Beans specification requires conversational
  state across invocations within a session and defines `NoSuchEJBException` when the bean is gone.
  Surviving loss of the container is a vendor HA feature. The TCK does not test it.

So **N unclustered replicas behind a load balancer is a supported, spec-conformant topology**, and
a mechanism that only works when clustered can never be our only mechanism. That is not a
preference; it is what we would have to tell a customer who does not run a cluster.

---

## 5. Questions to ask

Grouped by what each answer unblocks. The first group is what we need in order to scope an
integration skeleton on our side.

### A. Scope — needed before we can plan any integration

1. **Is "default solution" meant as the default for web session routing, or as a replacement for
   EJB-over-HTTP strict routing?** If the former, we agree and there is nothing to resolve.
2. **For a resource whose owner is not derivable from a hash — a transaction, where the owning node
   is where it began — how does the receiving member determine the owner?** If the answer involves
   new cluster-wide state, what is its write volume, consistency requirement and lifecycle?
3. **Does "extending to remote EJB invocations" (the Future Work bullet) mean distributable SFSBs,
   where the hash works, or transactional invocations, where it does not?** These are very
   different pieces of work and it changes what we would build against.
4. **Timeline and stability:** which release, and what is the path from `experimental` to `default`?

### B. Design — affects whether the two compose

5. **Would the EJB handler consume the existing `StrictStickinessHost` header** and the existing
   server-side check in `ServerHandlers`, rather than introducing a parallel mechanism?
6. **How would XA enlistment work after a forward** — if node A forwards an invocation to node B
   mid-transaction, which is the participant and where does the branch register?
7. **Is the registry work (member → reachable listener address via socket-binding
   `client-mappings`) being built as shared infrastructure**, or as `distributable-web` internals?

### C. Non-interference — cheap to answer, protects us either way

8. **Our EJB endpoints mint a JSESSIONID-shaped cookie purely as a routing token** under
   `/wildfly-services`, with no session in any session manager. We expect the handler to resolve
   nothing and fall through. Can you confirm a lookup miss is a clean fall-through rather than an
   error path?
9. **Is the optimal topology (single-owner distributed cache, shared non-local store, state transfer
   disabled) a requirement or merely a benefit?** Does the handler still behave correctly on a
   default replicated cache?

### D. The measurement we are offering

10. We can run our 106-test conformance suite against a **plain round-robin proxy with clustering
    enabled** — no 22252 needed, just a non-strict configuration. The set of tests that fail is the
    precise specification of what server-side auto-correction would have to solve for EJB. **Would
    that be useful to you?** It converts this from an argument into a list.

### E. For the transaction team, not clustering

11. **What is the actual error surface when a transactional invocation lands on the wrong node?**
    WFLY-22192 B2 cites `WFTXN0031` ("commit not allowed on imported transaction"), but that
    message is guarded by `isImported()` in `LocalTransaction.commit()`, which looks like the D3
    outside-cluster-coordinator constraint rather than a misroute symptom. We would like the
    correct citation before the policy document states one.
12. **When a second node imports the same global transaction** because call #2 was misrouted, what
    is the resulting state — two subordinates for one global transaction — and how does it fail at
    commit? This is the concrete scenario we want to describe accurately in the policy.
