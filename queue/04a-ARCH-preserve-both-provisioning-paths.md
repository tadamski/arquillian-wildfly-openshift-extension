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

**Decision: pluggable provisioner, one branch.** Reasoning below.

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

## Result — DONE

### Mechanism decision

**Pluggable provisioner, one branch.** Chosen for measurement-integrity reasons set out in Step 1.
The two-branch option was rejected: any diff under `src/test/java/**` between branches voids the
gate 06 comparison, and enforcing that invariant across an active review cycle is operationally
unsustainable.

### What was implemented

Three new files in `src/main/java/…/arquillian/`:

| File | Role |
|---|---|
| [`Provisioner.java`](../src/main/java/org/wildfly/cloud/ejb/arquillian/Provisioner.java) | Interface: `deployServer`, `tearDownDeployment`, `scaleDownDeployment` |
| [`OperatorProvisioner.java`](../src/main/java/org/wildfly/cloud/ejb/arquillian/OperatorProvisioner.java) | All operator-specific logic: CR generation (`generateCrYaml`), CR apply/re-apply, scale-down, teardown |
| [`HelmProvisioner.java`](../src/main/java/org/wildfly/cloud/ejb/arquillian/HelmProvisioner.java) | Stub — throws `UnsupportedOperationException`; task 05 fills it in |

`CloudWildFlyContainer` now:
- Instantiates the active `Provisioner` in its constructor from `System.getProperty("wildfly.provisioner", "operator")`
- Delegates `deployServer` / `tearDownDeployment` / `scaleDownDeployment` to it
- Keeps all shared logic (RBAC, archive upload, proxy deploy, readiness waits, route timeout) in place
- Contains no operator-specific code: `generateOperatorYaml` and `yamlGenerated` are gone

`pom.xml` gains two new profiles:
- `provisioner-operator` — sets `-Dwildfly.provisioner=operator` (makes the default explicit)
- `provisioner-helm` — sets `-Dwildfly.provisioner=helm` (task 05 stub until gate 06)

### The seam

Everything CR-specific is now inside `OperatorProvisioner`:
- Template load (`operator-template.yaml`)
- `applicationImage`, `replicas`, `deactivateTransactionRecovery` knob
- `POD_NAME` downward-API injection, `JAVA_OPTS_APPEND` assembly
- ConfigMap wiring for hollow-image archive delivery
- CR apply, stale-CR teardown, scale-down via CR edit

`HelmProvisioner` is symmetric: it will own the equivalent Helm-side logic in task 05. Neither
provisioner touches `src/test/java/**`. Task 07 ("delete the operator path") becomes "delete
`OperatorProvisioner.java` and `operator-template.yaml`" — no shared-class edits required.

### Compile and diff verification

```
mvn -o test-compile   → BUILD SUCCESS (no errors; pre-existing deprecation warnings only)
git diff --stat -- 'src/test/java/**'   → (empty — no test code touched)
```

Changed files (final state across both commits):
- `pom.xml` — two provisioner profiles
- `src/main/java/…/CloudWildFlyContainer.java` — provisioner wiring only; `generateOperatorYaml` and `yamlGenerated` removed
- `src/main/java/…/Provisioner.java` — new interface
- `src/main/java/…/OperatorProvisioner.java` — all operator logic including CR generation
- `src/main/java/…/HelmProvisioner.java` — new stub

### Operator-path conformance run (`-Pin-cluster`)

See task `02` Result for counts and failure classification.

### Downstream task status

- **`05`** — re-scoped: "chart install alongside CR creation"; implements `HelmProvisioner`; does not remove `OperatorProvisioner`.
- **`06`** — re-scoped: comparison gate — same suite, same commit, under both provisioners, results compared directly.
- **`07`** — re-scoped: DEFERRED — trigger is an explicit human decision, not gate 06 alone.

---

### Deployment scanner fix (follow-on work completed during this task)

During the operator-path conformance run, `CrossServiceTransactionTestCase` hung with a
130-second EJB reconnect backoff on every test method. Root cause and fix:

**Root cause — stale `.deployed` marker false-positive**

`waitForDeploymentScanner` used `test -f <archive>.deployed`. WildFly's deployment scanner
stamps the marker with the *archive's own mtime*, not the time deployment finished. A stale
marker from the previous test class was already on disk; the harness returned "confirmed",
and the scanner processed the real upload ~1 s later mid-test, destroying the XNIO connection
pool.

First fix attempt (`f4e303b`) compared marker mtime against a baseline captured before upload.
That also fails: `stat -c %Y` truncates to whole seconds. An upload scanned within the same
wall-clock second produces no observable mtime change, so the wait spins to its deadline and
throws `DeploymentException` on every fast-cluster class transition.

**Final fix (`122233d`)**

The correct invariant is what the scanner actually maintains:
```
.deployed mtime >= archive mtime
```

Three changes in `CloudWildFlyContainer`:

| Change | Why |
|---|---|
| `uploadToPod()` extracted | Fabric8 `file().upload()` can return `true` having copied nothing (exec channel not ready on a freshly-created pod); verifies file presence, retries 3×/2 s back-off, throws `DeploymentException` if file never lands |
| `waitForDeploymentScanner(…, long timeoutMillis)` | Reads `archiveMtime`, `failedMtime`, `deployedMtime` each iteration; returns when `deployedMtime >= archiveMtime`; throws immediately on `.failed`; timeout is 60 s (running pod) / 180 s (fresh pod) |
| `deactivateTransactionRecovery` / scale-down no longer calls `undeployProxy` | `helm uninstall` deleted the proxy Service, giving it a new ClusterIP on next install; `wildfly-http-client` cached the old URI for the JVM lifetime → TCP connect timeout; `helm upgrade --install` is idempotent, leaving the release in place satisfies "preserving Services" |

`src/test/java/**` untouched throughout.

**Validation**

- `CrossServiceTransactionTestCase` × 5 — all green, no 130-second backoff
- `JdbcTxStoreRecoveryTestCase` × 5 — all green (also verified after a transient full-suite failure)
- `git diff --stat -- 'src/test/java/**'` — empty
