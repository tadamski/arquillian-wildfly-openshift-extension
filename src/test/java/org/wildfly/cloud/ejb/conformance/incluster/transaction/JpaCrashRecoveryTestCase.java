package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertTrue;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.KubernetesHelper;
import org.wildfly.cloud.ejb.conformance.incluster.transaction.crash.CrashRemote;
import org.wildfly.cloud.ejb.conformance.incluster.transaction.crash.CrashServiceBean;
import org.wildfly.cloud.ejb.conformance.incluster.transaction.crash.CrashXAResource;
import org.wildfly.cloud.ejb.conformance.incluster.transaction.local.Foo;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;

/**
 * Tests JPA crash recovery using CrashXAResource to halt the JVM mid-2PC commit.
 *
 * Flow:
 * 1. CrashServiceBean enlists CrashXAResource FIRST, then does JPA work
 * 2. On commit, all resources prepare successfully
 * 3. CrashXAResource.commit() calls Runtime.halt(1) — JVM dies before JPA resource commits
 * 4. Pod restarts (StatefulSet), recovery manager reads TX log from JDBC store
 * 5. Recovery manager commits the prepared JPA/PostgreSQL resource
 * 6. JPA data appears in database — verifiable via JDBC query
 */
@RunWith(Arquillian.class)
public class JpaCrashRecoveryTestCase {

    private static final String NS = Constants.OPENSHIFT_NAMESPACE;
    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";
    private static final String DEPLOYMENT = "crashrecovery";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(JpaCrashRecoveryTestCase.class);
        war.addClasses(CrashRemote.class);
        war.addClasses(KubernetesHelper.class, Constants.class);
        war.addAsManifestResource("wildfly-config.xml");
        war.addAsManifestResource(new StringAsset(
                "<jboss-deployment-structure xmlns=\"urn:jboss:deployment-structure:1.2\">" +
                "<deployment><dependencies>" +
                "<module name=\"org.jboss.ejb-client\"/>" +
                "</dependencies></deployment>" +
                "</jboss-deployment-structure>"), "jboss-deployment-structure.xml");
        return war;
    }

    @Deployment(name = "crashrecovery")
    public static WildFlyServerDescriptor crashrecovery() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, DEPLOYMENT + ".jar");
        jar.addClasses(CrashRemote.class, CrashServiceBean.class, CrashXAResource.class, Foo.class);
        jar.addAsManifestResource("persistence.xml");
        return new WildFlyServerDescriptor(jar)
                .addLayers("postgresql-default-datasource")
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD)
                .setJdbcTxStore(true)
                .setXaDatasource(true)
                .setFatImage(true)
                .setDeactivateTransactionRecovery(true)
                .addSystemProperty("POSTGRESQL_USER", "postgres")
                .addSystemProperty("POSTGRESQL_PASSWORD", "postgres")
                // Per-deployment database so this test's foo/jbosststxtable are isolated from the
                // other recovery deployments — required for a clean full `mvn clean test` run.
                .addSystemProperty("POSTGRESQL_DATABASE", DEPLOYMENT)
                .addSystemProperty("POSTGRESQL_HOST", "postgres." + NS + ".svc.cluster.local");
    }

    @After
    public void cleanup() {
        // No method scales the deployment down — crashed pods are restarted in-place
        // by the StatefulSet — so there is nothing to scale back. Best-effort DB
        // cleanup only (runs client-side, so it may be a no-op; unique per-run names
        // in the crash tests are what actually guarantee isolation across runs).
        for (int retry = 0; retry < 10; retry++) {
            try {
                CrashRemote svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
                svc.cleanupDatabase();
                System.out.println("cleanup: database cleaned via pod-0");
                return;
            } catch (Exception e) {
                System.out.println("cleanup: retry " + retry + ": " + e.getMessage());
                try { Thread.sleep(3_000); } catch (InterruptedException ie) { break; }
            }
        }
        System.out.println("cleanup: WARNING — could not clean database");
    }

    @Test
    @OperateOnDeployment("client")
    public void testBaselineJpaCommit() throws Exception {
        CrashRemote svc = lookupCrashRemote();

        svc.persist("baseline");
        int barCount = svc.getBarCount("baseline");
        System.out.println("Baseline JPA commit: barCount=" + barCount);
        assertTrue("Baseline barCount should be 1, got: " + barCount, barCount == 1);
    }

    @Test
    @OperateOnDeployment("client")
    public void testJpaCrashRecovery() throws Exception {
        CrashRemote svc = lookupCrashRemote();

        System.out.println("Calling persistAndCrash — pod will halt during 2PC commit");
        boolean crashed = false;
        try {
            svc.persistAndCrash("crash-jpa");
        } catch (Exception e) {
            crashed = true;
            System.out.println("Expected exception after halt: " + e.getClass().getSimpleName()
                    + ": " + e.getMessage());
        }
        assertTrue("persistAndCrash should cause a communication failure", crashed);

        System.out.println("Waiting for pod to restart after halt...");
        Thread.sleep(2_000);
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 300_000);
        Thread.sleep(5_000);

        svc = lookupCrashRemote();
        int barCount = -1;
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                barCount = svc.getBarCount("crash-jpa");
                if (barCount >= 0) {
                    break;
                }
            } catch (Exception e) {
                System.out.println("getBarCount retry " + attempt + ": " + e.getMessage());
                Thread.sleep(5_000);
                svc = lookupCrashRemote();
            }
            Thread.sleep(5_000);
        }

        assertTrue("JPA data should be recovered after 2PC crash, got barCount=" + barCount,
                barCount == 1);

        // Check log-store for lingering in-doubt TXs. CrashXAResource.recover()
        // returns empty, so its TX branch stays in the log-store permanently —
        // this is expected. The JPA resource IS recovered (barCount == 1 above).
        String pod0Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-0");
        String pod1Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-1");
        for (String podIp : new String[]{pod0Ip, pod1Ip}) {
            KubernetesHelper.managementQuery(podIp,
                    "{\"operation\":\"probe\","
                    + "\"address\":[{\"subsystem\":\"transactions\"},{\"log-store\":\"log-store\"}]}",
                    PRINCIPAL, PASSWORD);
            String logStore = KubernetesHelper.managementQuery(podIp,
                    "{\"operation\":\"read-children-names\","
                    + "\"address\":[{\"subsystem\":\"transactions\"},{\"log-store\":\"log-store\"}],"
                    + "\"child-type\":\"transactions\"}",
                    PRINCIPAL, PASSWORD);
            if (!logStore.contains("[]")) {
                System.out.println("In-doubt TXs on " + podIp + " (expected from"
                        + " non-recoverable CrashXAResource): " + logStore);
            }
        }
    }

    /**
     * Crash during PREPARE phase — different recovery path from commit-phase crash.
     * When the JVM halts during prepare, the TM never logged a commit decision
     * (presumed abort). After restart, no recovery should happen — the JPA data
     * must NOT appear in the database.
     */
    @Test
    @OperateOnDeployment("client")
    public void testPreparePhaseCrashRollsBack() throws Exception {
        CrashRemote svc = lookupCrashRemote();

        // Baseline: clean slate
        svc.persist("prepare-baseline");
        assertTrue("Baseline should work", svc.getBarCount("prepare-baseline") == 1);

        boolean crashed = false;
        try {
            svc.persistAndCrashOnPrepare("prepare-crash");
        } catch (Exception e) {
            crashed = true;
        }
        assertTrue("persistAndCrashOnPrepare should cause a communication failure", crashed);

        Thread.sleep(2_000);
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 300_000);
        Thread.sleep(5_000);

        svc = lookupCrashRemote();
        int barCount = -1;
        for (int attempt = 0; attempt < 10; attempt++) {
            try {
                barCount = svc.getBarCount("prepare-crash");
                break;
            } catch (Exception e) {
                Thread.sleep(5_000);
                svc = lookupCrashRemote();
            }
        }

        assertTrue("Prepare-phase crash must result in rollback — data must NOT be in DB,"
                + " got barCount=" + barCount,
                barCount == -1);
    }

    /**
     * Multiple entities in a single TX that crashes mid-commit. Recovery must
     * commit ALL prepared resources — not just the first one. Verifies the
     * recovery manager handles the full set of in-doubt work within one TX.
     */
    @Test
    @OperateOnDeployment("client")
    public void testMultiEntityCrashRecovery() throws Exception {
        CrashRemote svc = lookupCrashRemote();

        String[] names = {"multi-a", "multi-b", "multi-c"};

        boolean crashed = false;
        try {
            svc.persistMultipleAndCrash(names);
        } catch (Exception e) {
            crashed = true;
        }
        assertTrue("persistMultipleAndCrash should cause a communication failure", crashed);

        Thread.sleep(2_000);
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 300_000);
        Thread.sleep(5_000);

        svc = lookupCrashRemote();
        for (String name : names) {
            int barCount = -1;
            for (int attempt = 0; attempt < 20; attempt++) {
                try {
                    barCount = svc.getBarCount(name);
                    if (barCount >= 0) {
                        break;
                    }
                } catch (Exception e) {
                    Thread.sleep(5_000);
                    svc = lookupCrashRemote();
                }
                Thread.sleep(5_000);
            }

            assertTrue("Entity '" + name + "' should be recovered after multi-entity"
                    + " 2PC crash, got barCount=" + barCount,
                    barCount == 1);
        }
    }

    /**
     * Cross-pod recovery over the SHARED JDBC TX store: crash pod-1 mid-2PC, then
     * verify pod-0 recovers pod-1's XA-prepared PostgreSQL branch — WHILE pod-1 is
     * still down — via pod-0's periodic recovery scan (xaRecoveryNodes=*).
     *
     * Attribution by timing gate (no scale-down): the StatefulSet always restarts a
     * crashed pod, so a scale-down-to-orphan is unwinnable — the operator refuses to
     * scale down until the pod is Running again, by which point it has already
     * self-recovered. Instead we exploit the timing: pod-0's periodic recovery fires
     * every ~10s (periodicRecoveryPeriod), whereas pod-1's container restart takes
     * ~35s. Observing the recovered row on pod-0 while the StatefulSet still reports
     * readyReplicas &lt; 2 (pod-1 not yet back) proves pod-0 — not pod-1 — performed
     * the recovery. The data was NOT committed at crash time (the JVM halted mid-2PC),
     * so any later appearance is recovery, and pod-1 being down rules pod-1 out.
     *
     * Requires xaRecoveryNodes=* in standalone.xml.
     */
    @Test
    @OperateOnDeployment("client")
    public void testCrossPodRecovery() throws Exception {
        // Unique per-run suffix — the shared `foo` table persists across runs and the
        // @After DB cleanup runs client-side (can't reach the cluster), so a fixed
        // name could match a stale row from a prior run and pass spuriously.
        String name = "cross-pod-recovery-" + System.currentTimeMillis();

        CrashRemote pod1Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-1");
        boolean crashed = false;
        try {
            pod1Svc.persistAndCrash(name);
        } catch (Exception e) {
            crashed = true;
        }
        assertTrue("persistAndCrash should cause a communication failure", crashed);

        // Poll pod-0 for the recovered row while pod-1 is still down. Success is
        // barCount==1 observed while readyReplicas < 2 — a peer recovered it. If
        // pod-1 comes back (readyReplicas==2) before we witness that, attribution is
        // lost and the test fails: we cannot then distinguish pod-0's recovery from
        // pod-1's own startup recovery.
        CrashRemote pod0Svc = null;
        boolean witnessed = false;
        int lastBarCount = -1;
        int lastReady = -1;
        long deadline = System.currentTimeMillis() + 300_000;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(3_000);

            int ready;
            try {
                ready = KubernetesHelper.getReadyReplicas(NS, DEPLOYMENT);
            } catch (Exception e) {
                System.out.println("readyReplicas check: " + e.getMessage());
                continue;
            }
            lastReady = ready;

            int barCount = -1;
            try {
                if (pod0Svc == null) {
                    pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
                }
                barCount = pod0Svc.getBarCount(name);
            } catch (Exception e) {
                System.out.println("Cross-pod recovery check: " + e.getMessage());
                pod0Svc = null;
            }
            lastBarCount = barCount;

            if (barCount == 1 && ready < 2) {
                witnessed = true;
                System.out.println("Cross-pod recovery witnessed: pod-0 sees barCount=1"
                        + " while StatefulSet readyReplicas=" + ready + " (pod-1 down)");
                break;
            }
            if (barCount == 1 && ready >= 2) {
                // Recovered, but pod-1 is already back — cannot attribute to pod-0.
                System.out.println("barCount=1 but pod-1 already Ready (readyReplicas="
                        + ready + ") — attribution ambiguous");
                break;
            }
        }

        assertTrue("Cross-pod recovery must be witnessed on pod-0 (barCount=1) WHILE"
                + " pod-1 is still down (readyReplicas < 2), proving the shared JDBC"
                + " store let a peer recover pod-1's XA-prepared branch. lastBarCount="
                + lastBarCount + ", lastReady=" + lastReady, witnessed);

        // Let pod-1 finish restarting so subsequent methods see a healthy cluster.
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 300_000);
    }

    private CrashRemote lookupCrashRemoteOnPod(String podName) throws Exception {
        String podIp = KubernetesHelper.getPodIp(NS, podName);

        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY,
                    "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL,
                    "http://" + podIp + ":8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (CrashRemote) ic.lookup("java:" + DEPLOYMENT + "/CrashServiceBean!"
                    + CrashRemote.class.getName());
        });
    }

    private CrashRemote lookupCrashRemote() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY,
                    "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://" + DEPLOYMENT + "-proxy." + NS
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (CrashRemote) ic.lookup("java:" + DEPLOYMENT + "/CrashServiceBean!"
                    + CrashRemote.class.getName());
        });
    }
}
