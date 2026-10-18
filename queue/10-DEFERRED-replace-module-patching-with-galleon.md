# 10 — Replace post-provisioning module patching with Galleon overrides (DEFERRED)

> ⏸ **DEFERRED.** Long-standing, and the suite has been passing with it. Not urgent — but recorded
> so it is a decision rather than something nobody ever looked at. Pick up during a harness refactor.

## The problem

`CloudWildFlyContainer` mutates a provisioned server in nine places after Galleon has built it.
Those fall into two categories, and only one is a real problem.

**Acceptable — configuration.** `configureUsers`, `configureRecoveryAuthentication`,
`configureTransactionTimeout`, `configureJdbcTxStore`, `configureXaDatasource`,
`configurePassivationCache`. These set up a server configuration a customer could also have.
WFLY-22192 already tracks who should own each of them in production ("platform ownership of the
cloud runtime configuration the conformance suite injects by hand").

**Not acceptable — swapping library internals.** `fixHttpClientModule` (replaces the four
`org.wildfly.http-client` jars with `2.2.0.Final-SNAPSHOT` and rewrites `module.xml` by regex) and
`fixEjb3ModuleXml` (injects a `jakarta.ejb.api` dependency into `org.jboss.ejb3`'s `module.xml`).

The objection is not that it is ugly. It is that **the resulting server is not an artifact anyone
ships**. The suite certifies a build that exists nowhere, that no customer can reproduce, and whose
contents depend on a regex matching.

That stopped being theoretical in task `04`: the swap covered only `common`, leaving
`naming`/`ejb`/`transaction` at 2.1.5. WEJBHTTP-153 had removed
`org.wildfly.httpclient.common.HttpServerHelper`, so the naming module failed to install,
`/wildfly-services/naming` was never registered, and lookups returned 404 from a server that booted
and looked healthy. Three cached images existed, one skewed and two clean, so results depended on
which image a deployment happened to draw — **which is why gate `02` reported GREEN.** Fixed in
`0d9b928` by swapping all four, but the mechanism that allowed a partial apply is unchanged.

## Why the need is legitimate

The suite validates WEJBHTTP-81, which is unreleased, so the server must run the snapshot
`wildfly-http-client` while the cloud image ships the last release. Testing unreleased artifacts
against a released runtime is a normal thing to need. Only the *mechanism* is wrong.

## The fix

The repo already provisions through Galleon (`galleon-api`, `galleon-maven-plugin` in the pom). The
WildFly Galleon plugin accepts a **`jboss-overridden-artifacts`** provisioning option — a list of
`groupId:artifactId:version` overriding what the feature-pack would install.

That is declarative, applied by Galleon rather than by regex, and **atomic**: either all four
artifacts are overridden or provisioning fails. It cannot half-apply, which is the exact failure
mode above. It also deletes ~60 lines of XML string-munging.

Do the same for `fixEjb3ModuleXml` if an equivalent mechanism exists; if not, record why it has to
stay.

## Steps

1. Move the four `org.wildfly.http-client` artifacts into `jboss-overridden-artifacts` at
   provisioning time; delete `fixHttpClientModule`.
2. Prove it cannot half-apply: provision with a deliberately bogus version and confirm provisioning
   **fails** rather than producing a bootable server.
3. Confirm the provisioned server reports one consistent version across all four modules.
4. Evaluate `fixEjb3ModuleXml` the same way; fix or justify.
5. Re-run the suite and compare against the baseline in task `02`'s `## Result`.

## Removal condition

When `wildfly-http-client` 2.2.0 is released and the cloud image picks it up, the override goes away
entirely. Note that in the task when it happens, and delete this file.

## Do NOT

- Treat this as a blocker. The suite passes today; this is about making it trustworthy, not making
  it work.
- Change test code.
