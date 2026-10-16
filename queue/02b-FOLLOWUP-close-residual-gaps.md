# 02b — FOLLOW-UP to 02a: close the residual gaps

> Continuation of task `02a`, for the same agent. Your `queue/02a-RESULT-enforcement-design.md`,
> the three tested VAP policies, and the 14-invariant table are the input. Still blocks Phase B.

## Goal

Your residual-risk list has five entries. **Four of them look closable with the mechanism you already
built.** Get the list down to one structural gap before this goes to the cloud team — "five gaps,
one serious" is a much weaker story than "one gap, and another team already owns it."

Also fix one trap in the ConfigMap policy that the current test did not catch.

## Part 1 — attempt the four closable residuals

For each: write the policy, test it on CRC the way you tested the first three, and report either
WORKS (with evidence) or NOT EXPRESSIBLE (with the specific reason).

1. **HPA scale-past-MAX via the scale subresource.** You recorded this as unblockable because the
   subresource bypasses an `UPDATE` policy on StatefulSet. `matchConstraints` can target subresources
   directly — try `resources: ["statefulsets/scale"]`. The admitted object is the Scale object, so
   the replica count is at `object.spec.replicas` rather than where your existing policy looks.
   This is the most valuable of the four: it is the one an HPA can trip unattended.

2. **Env drift (I2/I3).** A policy on StatefulSet `UPDATE` asserting the container env still contains
   `POD_NAME` (downward API, `metadata.name`) and that `JAVA_OPTS_APPEND` still contains
   `-Djboss.node.name=$(POD_NAME)`. Silent wrong node identity breaks both routing and recovery, so
   this is worth real effort.

3. **OpenShift Route backend (I7).** A VAP can match any resource, including
   `route.openshift.io/v1` `Route`. Mirror your Ingress policy: reject a Route whose `spec.to.name`
   is not the proxy Service. Mark it clearly as OpenShift-only and make it conditional in the chart
   so it does not break installs on vanilla Kubernetes.

4. **KUBE_PING RBAC deletion (I8).** A policy on `DELETE` (oldObject is populated) protecting the
   Role/RoleBinding. **Check this does not break `helm uninstall`** — see Part 2, same problem.

## Part 2 — fix the ConfigMap policy's exemption

You tested it as *"`developer` blocked, `kubeadmin` allowed."* That is the wrong exemption. Helm
upgrades run as whoever runs them, which in most real setups is not a cluster-admin — so as written
the policy plausibly blocks `helm upgrade` for ordinary users.

- Key the exemption on the **chart's own identity** (its ServiceAccount), not on cluster-admin.
- Change the acceptance test from "kubeadmin can edit" to **"`helm upgrade` succeeds and a manual
  `kubectl edit` by a normal user is rejected."**
- Apply the same reasoning to any DELETE-blocking policy from Part 1 item 4 versus `helm uninstall`.

## Part 3 — two corrections to the result document

1. **Reword the MAX-breach severity.** You describe it as "loud (503 storm)". It is not loud.
   Over-MAX pods are absent from the proxy config entirely, so they receive no traffic and their
   tokens 503; capacity quietly fails to materialise while everything else looks healthy. Describe
   it as a **silent** failure. Calling it loud is how it survives review.

2. **Rescope the I13 sign-off request.** Do not ask the transaction team to accept the
   recovery-aware scale-down gap unconditionally — its severity depends entirely on the object store:
   - **shared JDBC store + `xaRecoveryNodes=*`** → a survivor recovers the branch; the operator's
     deferral was never load-bearing here
   - **per-pod file/PVC store** → genuinely stranded until that ordinal returns

   Rewrite the ask as: *"with the shared JDBC store mandated, is the scale-down gap acceptable, and
   what is the timeline for the per-pod-store case?"* Also request: does the replacement cover the
   same cases, when does it land relative to Phase B, and what is the interim posture.

## Acceptance

- Each of the four residuals is either closed with a CRC-tested policy, or documented as not
  expressible with the specific reason.
- `helm upgrade` demonstrably still works with the ConfigMap policy active; a normal-user
  `kubectl edit` is still rejected.
- `02a-RESULT-enforcement-design.md` updated with both corrections and the new residual list.
- The I13 ask is rewritten as a scoped question.

## Do NOT

- Weaken a policy to make a test pass. A policy that admits the thing it exists to reject is worse
  than no policy, because it looks like coverage.
- Propose a controller, webhook server, or sidecar for anything that turns out not to be expressible
  — record it as residual instead. That decision belongs to task `02a`'s recommendation, not here.
- Start Phase B.

## Report

Updated residual list (target: one entry, I13), the new policies with test evidence, the
`helm upgrade` result, and the rewritten I13 question ready to send to the transaction team.
