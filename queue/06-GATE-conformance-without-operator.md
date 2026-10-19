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

**0. Settle the denominator first.** README §6 says the in-cluster profile executes **60** tests;
the last recorded run (task `02` Result) reported **11**. Until that is explained, there is nothing
to compare against. Resolve it before running anything else, and correct whichever document is
wrong.

**1. Operator path — the reference run.** Operator scaled to 1.

```bash
oc scale deploy/wildfly-operator -n wildfly-testsuite --replicas=1
mvn clean test -Pin-cluster                      # operator is the default provisioner
```

Record executed-test count, pass/fail list, and wall-clock. Run it **twice**.

**2. Helm path — the candidate run.** Same commit, same suite, no code changes between runs.

```bash
mvn clean test -Pin-cluster -Pprovisioner-helm
```

Confirm during the run that `oc get wildflyserver -n wildfly-testsuite` returns nothing. Run it
**twice**.

**3. Compare, test by test.** Not "both green" — the same set of tests passing and the same set
failing. Classify every delta as: caused by the Helm path / pre-existing (per task `02`) /
known-accepted (README §6).

**4. The scale test — the thing only this gate can do.** Scale a deployment 2→4→2 and confirm
routing follows with no proxy config change and no HAProxy reload. Evidence: proxy ConfigMap
`resourceVersion` unchanged, HAProxy PID-1 start time unchanged across the cycle, and the
`backend/server` field in the HAProxy log matching the token on every request. Gate `02` could not
test this because the operator was still regenerating config.

**5. Coexistence.** Task `05` only ran the Helm path with the operator scaled to 0. The dual-path
design in `04a` claims both coexist, so run the Helm profile **once with the operator running** and
confirm it does not interfere — there is no CR for it to reconcile, but prove it rather than
assume.

## Acceptance

- The executed-test count discrepancy is resolved and both paths report the same denominator.
- `-Pin-cluster` green **twice** on each provisioner.
- The two paths' pass/fail sets **match**, with every delta classified.
- **Zero wrong-pod deliveries**, stated explicitly, with HAProxy `backend/server` evidence.
- Scale 2→4→2 with no proxy config change and no reload.
- The Helm run creates **no** `WildFlyServer` CR.
- The Helm path works with the operator running.

## Do NOT

- Treat "both runs green" as sufficient. This is a **comparison** gate: the question is whether the
  two paths behave identically, not whether each passes in isolation.
- Change any code between the two runs. Same commit, or the comparison is meaningless.
- Loosen the proxy. See the known-accepted failures in README §6.
- Read a `helm exited 1` as evidence against the Helm provisioner without checking task `02`'s
  Result — it is a recorded pre-existing flake on the **operator** path.
- Treat a green gate as licence to delete the operator. That is `07`, and `07` is deferred behind an
  explicit human decision (`04a`).

## Report

Append a `## Result`: the denominator resolution, four run outcomes with counts and failure lists,
the test-by-test comparison with deltas classified, the scale-test evidence, the coexistence
result, an explicit wrong-pod statement, and **verdict GREEN or RED**.
