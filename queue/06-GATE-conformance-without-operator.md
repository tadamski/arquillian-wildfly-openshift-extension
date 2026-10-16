# 06 — GATE 2: full conformance run with no operator

> Read `queue/README.md` §6. Requires tasks `03`, `04`, `04a`, `05`.
>
> ⚠️ **RE-SCOPED by `04a`.** This is now a **comparison** gate: the identical suite, at the same
> commit, run under both provisioners and set against each other. Stronger than a standalone green
> run, and it is the payoff for keeping both paths. It licenses *confidence* in the Helm path — it
> does **not** license deleting the operator path, which is now a separate human decision (`07`).

## Goal

Prove the Helm-provisioned stack is conformance-equivalent to the operator-provisioned one, by
running the same suite under each and comparing the results directly.

## Steps

1. Bring up a **clean** namespace with no operator installed at all. Confirm:
   `oc get deploy wildfly-operator` → not found; `oc get wildflyserver` → no resources.
2. Run the in-cluster profile:
   ```bash
   mvn clean test -Pin-cluster
   ```
   *(Note: Outside-cluster tests `-Poutside-cluster` are currently WiP and skipped.)*
3. Compare against the gate `02` results, not against the original operator baseline — `02` is the
   nearest green state and isolates Phase B's contribution.
4. Run the in-cluster profile twice.
5. Scale a deployment 2→4→2 mid-suite (or in a targeted run) and confirm routing follows with no
   config regeneration and no reload. This is the property the operator used to provide and the one
   thing gate `02` could not test, since the operator was still running then.

## Acceptance

- Matches gate `02`'s in-cluster results.
- `-Pin-cluster` green twice.
- **Zero wrong-pod deliveries.**
- Scale up and down works with no proxy config change and no reload.
- No operator present anywhere in the namespace.

## Do NOT

- Leave the operator installed "just in case" — a running operator reconciling alongside the chart
  invalidates the entire result, and may quietly fix something the chart got wrong.
- Loosen the proxy. See the known-accepted failures in README §6.
- Proceed to `07` on a partial pass.

## Report

Append a `## Result` section: both profiles, the comparison against gate `02`, the scale test, an
explicit wrong-pod statement, and **verdict GREEN or RED**.
