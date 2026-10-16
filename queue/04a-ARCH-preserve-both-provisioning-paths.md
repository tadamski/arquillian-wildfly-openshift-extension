# 04a — ARCHITECTURE: keep both provisioning paths alive

> Runs before `05`. Changes the framing of `05`, `06` and `07`, which are currently written as if
> the operator goes away. **It does not.**

## Goal

The operator-provisioned topology is the validated one and the one WFLY-22192 currently documents.
The Helm topology is unproven until gate `06`. Both must remain runnable and maintained
side-by-side, indefinitely — not "until the chart is ready". Removing the operator path, if it ever
happens, is a separate decision taken later on evidence.

**Done means:** a single command selects either provisioning path, both stand up the testsuite, and
the conformance suite that runs against them is *the same code*.

## Step 1 — decide the mechanism, and record why

**Do not start implementing before this is reported.**

| Option | Assessment |
|---|---|
| **Pluggable provisioner, one branch** — a `Provisioner` interface in the Arquillian container with `OperatorProvisioner` and `HelmProvisioner` implementations, selected by a Maven profile or system property | **recommended** |
| Two long-lived branches (`main` = operator, `helm-no-operator` = chart) | fallback; see the invariant below before choosing it |

The argument for one branch is not tidiness, it is **measurement integrity**:

- The whole purpose of keeping both is comparability. Gate `06` is specified as "compare against
  gate `02`". That comparison is only valid if the suite is identical, and the only way to
  *guarantee* identical is for it to be the same file.
- The testsuite is actively changing — there is a human review pass underway
  (`../TEST-REVIEW-CLARIFICATIONS.md`). Every fix would have to land twice, and the branches begin
  drifting immediately.
- Both paths stay continuously buildable, so a break in either is visible the day it happens rather
  than at the next merge.
- Retiring the operator later becomes "delete one implementation class", not "reconcile two
  branches that have diverged for six months".

**If you choose two branches anyway, this invariant is non-negotiable:** the diff between them must
touch **only** provisioning — `CloudWildFlyContainer`, the templates, the charts,
`prepare_project.sh`. Any diff under `src/test/java/**` means the two PoCs are no longer measuring
the same thing, and the comparison gate is void. State how you will enforce that.

## Step 2 — implement the selected mechanism

For the recommended option:

1. Extract the provisioning surface of `CloudWildFlyContainer` behind an interface. From the task
   `05` notes, that is at minimum: deploy (CR create vs `helm install`), readiness, teardown, and
   the `deactivateTransactionRecovery` knob.
2. `OperatorProvisioner` — the current behaviour, moved, not rewritten. It must stay bit-for-bit
   equivalent; this task introduces no behaviour change to the operator path.
3. `HelmProvisioner` — the new one. Task `05` fills it in; here it only needs to exist and be
   selectable.
4. Selection: a Maven profile (`-Pprovisioner-operator` / `-Pprovisioner-helm`) or a property, with
   **operator as the default** until gate `06` is green.
5. Keep `waitForProxyReady` / `waitForProxyDataPath` shared by both — the readiness contract is the
   same regardless of who created the pods, and that logic exists for a reason (see `05`).

## Step 3 — re-scope the downstream tasks

These are currently written for a world where the operator is deleted. Correct them:

- **`05`** — retitle from "chart install **replaces** CR creation" to "chart install **alongside** CR
  creation". It implements `HelmProvisioner`; it does not remove `OperatorProvisioner`.
- **`06`** — GATE 2 becomes a *comparison* run: the same suite under both provisioners, with the
  results set against each other. That is a stronger gate than the current wording and it is the
  payoff for this task.
- **`07`** — retitle from "Delete the operator path" to "Retire the operator provisioner
  (**DEFERRED** — needs an explicit decision, not just a green gate)". Keep the mechanical steps;
  change the trigger. A green gate `06` licenses *confidence*, not deletion.

## Acceptance

- The mechanism decision is recorded with its reasoning.
- Both paths stand the testsuite up on CRC from a clean namespace.
- `src/test/java/**` is untouched by this task — verify with `git diff --stat`.
- The operator path's behaviour is unchanged: run `-Pin-cluster` under it and match gate `02`.
- `05`, `06` and `07` are re-scoped per step 3.

## Do NOT

- Change test code. If the abstraction seems to require it, the abstraction is in the wrong place.
- Change operator-path behaviour while extracting it. Move the code; do not improve it. A behaviour
  change here would invalidate gate `02` as a baseline and you would not find out until gate `06`.
- Delete anything. That is `07`, and `07` is now deferred behind a human decision.
- Default to the Helm path before gate `06` is green.

## Report

The mechanism decision and why, the interface, confirmation that `src/test/java/**` is unchanged,
the operator-path run matching gate `02`, and the three re-scoped task files.
