package org.wildfly.arquillian.openshift.cluster;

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
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.incluster.failover.KubernetesHelper;
import org.wildfly.arquillian.openshift.incluster.transaction.crash.CrashRemote;
import org.wildfly.arquillian.openshift.incluster.transaction.crash.CrashServiceBean;
import org.wildfly.arquillian.openshift.incluster.transaction.crash.CrashXAResource;
import org.wildfly.arquillian.openshift.incluster.transaction.local.Foo;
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
                .addSystemProperty("POSTGRESQL_USER", "postgres")
                .addSystemProperty("POSTGRESQL_PASSWORD", "postgres")
                .addSystemProperty("POSTGRESQL_DATABASE", "postgres")
                .addSystemProperty("POSTGRESQL_HOST", "postgres." + NS + ".svc.cluster.local");
    }

    @After
    public void cleanup() {
        try {
            KubernetesHelper.scaleStatefulSet(NS, DEPLOYMENT, 2);
            KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 2);
            KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);
        } catch (Exception ignored) {}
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
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);
        Thread.sleep(5_000);

        System.out.println("Re-deploying archive via management API");
        KubernetesHelper.redeployArchive(NS, DEPLOYMENT, DEPLOYMENT + ".jar", 2, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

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
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);
        Thread.sleep(5_000);

        System.out.println("Re-deploying archive via management API");
        KubernetesHelper.redeployArchive(NS, DEPLOYMENT, DEPLOYMENT + ".jar", 2, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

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
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);
        Thread.sleep(5_000);

        System.out.println("Re-deploying archive via management API");
        KubernetesHelper.redeployArchive(NS, DEPLOYMENT, DEPLOYMENT + ".jar", 2, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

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
     * Cross-pod recovery: crash pod-1 mid-2PC, scale it away, trigger
     * recovery on pod-0, verify pod-0 recovers pod-1's XA-prepared
     * PostgreSQL resource from the shared JDBC TX store.
     * Requires xaRecoveryNodes=* in standalone.xml.
     */
    @Test
    @OperateOnDeployment("client")
    public void testCrossPodRecovery() throws Exception {
        CrashRemote pod1Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-1");

        boolean crashed = false;
        try {
            pod1Svc.persistAndCrash("cross-pod-recovery");
        } catch (Exception e) {
            crashed = true;
        }
        assertTrue("persistAndCrash should cause a communication failure", crashed);

        // Scale down to 1 replica so pod-1 cannot self-recover.
        // Scale StatefulSet directly for speed, then update the CR so the
        // operator doesn't fight the change.
        KubernetesHelper.scaleStatefulSet(NS, DEPLOYMENT, 1);
        KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 1);
        KubernetesHelper.waitForStatefulSetScaledDown(NS, DEPLOYMENT, 1, 240_000);

        // Periodic recovery runs every ~10s (configured via
        // periodicRecoveryPeriod system property in configureJdbcTxStore).
        // Poll until pod-0 recovers pod-1's XA-prepared data.
        CrashRemote pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
        int barCount = -1;
        for (int attempt = 0; attempt < 20; attempt++) {
            Thread.sleep(5_000);
            try {
                barCount = pod0Svc.getBarCount("cross-pod-recovery");
                if (barCount >= 0) {
                    break;
                }
            } catch (Exception e) {
                System.out.println("Cross-pod recovery check attempt " + attempt
                        + ": " + e.getMessage());
                pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
            }
        }

        assertTrue("Pod-0 must recover pod-1's XA-prepared data from the shared"
                + " JDBC TX store, got barCount=" + barCount,
                barCount == 1);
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
            table.put(Context.PROVIDER_URL, "http://" + DEPLOYMENT + "-haproxy." + NS
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (CrashRemote) ic.lookup("java:" + DEPLOYMENT + "/CrashServiceBean!"
                    + CrashRemote.class.getName());
        });
    }
}
