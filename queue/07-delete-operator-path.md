# 07 — Retire the operator provisioner (DEFERRED)

> ⛔ **DEFERRED by `04a`. Do not start on a green gate alone.**
>
> This task used to trigger on gate `06` passing. It no longer does. Both provisioning paths are
> maintained side-by-side indefinitely, and removing one is an explicit human decision taken on
> evidence — a green gate `06` licenses *confidence* in the Helm path, not deletion of the operator
> path. The operator topology is the one WFLY-22192 documents today and the one the review rests on.
>
> **Trigger:** a recorded decision from Tomasz that the operator path is no longer needed. Until
> then this file is a plan, not a queue item.

## Goal

When that decision comes: remove the operator wiring so there is exactly one way to stand up the
testsuite. Cleanup only — no behaviour change. If anything here changes behaviour, you are deleting
something that was still load-bearing.

## Steps

1. `../prepare_project.sh`: drop the operator section — `make install`, the registry exposure, the
   `podman build`/`push`, `make deploy`, the `OPERATOR_DIR` requirement, and the
   `add-role-to-user wildfly-operator` line. Keep the project creation and the Postgres build. Also
   drop the leftover `helm repo add haproxytech` line unless task `00`'s chart genuinely needs it.
2. Delete `../operator-template.yaml`.
3. Delete `../proxy-template.yaml` — the stale pre-WFLY-22192 non-strict config (README, task `00`
   context). Nothing references it.
4. Remove operator-specific Java: CR model classes, `generateOperatorYaml` remnants, unused imports.
   Keep `waitForProxyReady` / `waitForProxyDataPath`.
5. Update `../README.md` for the new setup flow: `crc start`, `./setup_crc.sh`,
   `./prepare_project.sh` with no `OPERATOR_DIR`, then `mvn test -P…`.
6. Sweep for stale references: `grep -rin "operator" --include=*.java --include=*.sh --include=*.md
   --include=*.xml . | grep -v target/ | grep -v queue/`. Comments in test code that merely *mention*
   the operator historically are fine to leave — do not edit test files.
7. `mvn -o test-compile`, then one in-cluster test end to end from a clean namespace using only the
   new instructions. Follow your own README literally; that is the point of this step.

## Acceptance

- `prepare_project.sh` runs with no `OPERATOR_DIR` and needs no operator checkout.
- Both template files gone; no dangling references outside `queue/` and test-code comments.
- `mvn -o test-compile` green; a smoke test passes from a clean namespace.
- Repo `README.md` describes the new flow accurately.

## Do NOT

- Delete or modify anything in `/home/tomek/workspace/wildfly-operator`. That repo is out of scope
  and its history is the record of why the strictness rules exist.
- Remove `waitForProxyReady` / `waitForProxyDataPath`.
- Touch `src/test/java/**`.

## Report

Deletion list, the updated setup flow, and confirmation that a clean-namespace run works from the
written instructions alone.
