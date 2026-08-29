package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Hashtable;
import java.util.Set;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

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
import org.wildfly.arquillian.openshift.incluster.transaction.local.Foo;
import org.wildfly.arquillian.openshift.incluster.transaction.local.ServiceBean;
import org.wildfly.arquillian.openshift.incluster.transaction.local.ServiceRemote;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;

/**
 * Tests crash recovery with a JDBC-backed TX object store (PostgreSQL).
 * Unlike file-based TX logs on per-pod PVCs, the JDBC store is shared
 * across all pods — any pod can recover another pod's orphaned transactions.
 * Verifies JPA transaction integrity after pod kill and cross-pod TX log
 * visibility through the shared database store.
 */
@RunWith(Arquillian.class)
public class JdbcTxStoreRecoveryTestCase {

    private static final String NS = Constants.OPENSHIFT_NAMESPACE;
    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";
    private static final String DEPLOYMENT = "txstore";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(JdbcTxStoreRecoveryTestCase.class);
        war.addClasses(ServiceRemote.class);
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

    @Deployment(name = "txstore")
    public static WildFlyServerDescriptor txstore() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, DEPLOYMENT + ".jar");
        jar.addClasses(ServiceRemote.class, ServiceBean.class, Foo.class);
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
            UserTransaction utx = lookupUserTransaction();
            if (utx.getStatus() != Status.STATUS_NO_TRANSACTION) {
                utx.rollback();
            }
        } catch (Exception ignored) {}
        try {
            KubernetesHelper.scaleStatefulSet(NS, DEPLOYMENT, 2);
            KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 2);
            KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);
        } catch (Exception ignored) {}
    }

    @Test
    @OperateOnDeployment("client")
    public void testJdbcTxStoreConfigured() throws Exception {
        String pod0Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-0");

        String txConfig = KubernetesHelper.managementQuery(pod0Ip,
                "{\"operation\":\"read-resource\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"include-runtime\":true}",
                PRINCIPAL, PASSWORD);

        assertTrue("JDBC store must be configured, got: " + txConfig,
                txConfig.contains("jdbc") || txConfig.contains("TxStoreDS"));

        String recoveryListener = KubernetesHelper.managementQuery(pod0Ip,
                "{\"operation\":\"read-attribute\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"name\":\"recovery-listener\"}",
                PRINCIPAL, PASSWORD);

        assertTrue("recovery-listener must be enabled for subordinate TX recovery, got: "
                + recoveryListener,
                recoveryListener.contains("true"));
    }

    @Test
    @OperateOnDeployment("client")
    public void testNodeIdentifiersAreUnique() throws Exception {
        String pod0Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-0");
        String pod1Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-1");

        String nodeQuery = "{\"operation\":\"read-attribute\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"name\":\"node-identifier\","
                + "\"resolve-expressions\":true}";
        String node0 = KubernetesHelper.managementQuery(pod0Ip, nodeQuery, PRINCIPAL, PASSWORD);
        String node1 = KubernetesHelper.managementQuery(pod1Ip, nodeQuery, PRINCIPAL, PASSWORD);

        assertTrue("TX node identifiers must differ across pods for JDBC store recovery"
                + " — pod-0: " + node0 + ", pod-1: " + node1,
                !node0.equals(node1));
    }

    @Test
    @OperateOnDeployment("client")
    public void testJpaTransactionBaseline() throws Exception {
        ServiceRemote svc = lookupServiceRemote();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        svc.createFoo("baseline-test");
        svc.incrementBarCount("baseline-test");
        svc.incrementBarCount("baseline-test");
        utx.commit();

        int count = svc.getBarCount("baseline-test");
        assertTrue("Bar count should be 2 after 2 increments, got: " + count, count == 2);
        System.out.println("Baseline JPA TX commit with JDBC TX store: barCount=" + count);
    }

    @Test
    @OperateOnDeployment("client")
    public void testRecoveryAfterPodKill() throws Exception {
        ServiceRemote svc = lookupServiceRemote();
        UserTransaction utx = lookupUserTransaction();

        boolean baselineOk = false;
        for (int retry = 0; retry < 5 && !baselineOk; retry++) {
            try {
                utx.begin();
                svc.createFoo("crash-test");
                utx.commit();
                baselineOk = true;
            } catch (Exception e) {
                System.out.println("Baseline failed (retry " + retry + "): " + e.getMessage());
                try { utx.rollback(); } catch (Exception ignored) {}
                svc = lookupServiceRemote();
                Thread.sleep(3000);
            }
        }
        assertTrue("Baseline TX should succeed", baselineOk);

        utx.begin();
        svc.createFoo("crash-recovery");
        svc.incrementBarCount("crash-recovery");
        System.out.println("TX active with JPA work — killing " + DEPLOYMENT + "-0");

        KubernetesHelper.deletePod(NS, DEPLOYMENT + "-0");

        boolean commitFailed = false;
        try {
            utx.commit();
        } catch (Exception e) {
            commitFailed = true;
            try { utx.rollback(); } catch (Exception ignored) {}
        }

        // deletePod sends SIGTERM — 2PC may complete before shutdown.
        // Both outcomes are valid; the post-restart liveness check is
        // the main assertion. For deterministic crash recovery, use
        // JpaCrashRecoveryTestCase (Runtime.halt via CrashXAResource).
        System.out.println(commitFailed
                ? "Commit failed after pod kill — recovery path exercised"
                : "Commit succeeded despite pod kill — 2PC completed before shutdown");

        KubernetesHelper.waitForPodReady(NS, DEPLOYMENT + "-0", 120_000);
        Thread.sleep(5_000);

        System.out.println("Re-deploying archive on restarted pod");
        KubernetesHelper.redeployArchiveOnPod(NS, DEPLOYMENT, DEPLOYMENT + ".jar",
                DEPLOYMENT + "-0", PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

        svc = lookupServiceRemote();
        boolean postRecoveryOk = false;
        String lastError = "no attempts";
        for (int retry = 0; retry < 10 && !postRecoveryOk; retry++) {
            try {
                utx.begin();
                svc.createFoo("post-crash-verify");
                svc.incrementBarCount("post-crash-verify");
                utx.commit();
                postRecoveryOk = true;
            } catch (Exception e) {
                lastError = e.getClass().getName() + ": " + e.getMessage();
                System.out.println("Post-recovery TX failed (retry " + retry + "): " + lastError);
                try { utx.rollback(); } catch (Exception ignored) {}
                svc = lookupServiceRemote();
                Thread.sleep(3000);
            }
        }
        assertTrue("Post-recovery TX should succeed but failed with: " + lastError,
                postRecoveryOk);

        int count = svc.getBarCount("post-crash-verify");
        assertTrue("Post-crash JPA data should be consistent, got barCount=" + count,
                count == 1);
        System.out.println("Post-crash recovery verified: barCount=" + count);
    }

    @Test
    @OperateOnDeployment("client")
    public void testCrossPodRecoveryWithSharedStore() throws Exception {
        String pod0Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-0");
        String pod1Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-1");

        String nodeQuery = "{\"operation\":\"read-attribute\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"name\":\"node-identifier\","
                + "\"resolve-expressions\":true}";
        String node0 = KubernetesHelper.managementQuery(pod0Ip, nodeQuery, PRINCIPAL, PASSWORD);
        String node1 = KubernetesHelper.managementQuery(pod1Ip, nodeQuery, PRINCIPAL, PASSWORD);
        System.out.println("Node identifiers: " + node0 + " / " + node1);

        ServiceRemote svc = lookupServiceRemote();
        UserTransaction utx = lookupUserTransaction();

        boolean baselineOk = false;
        for (int retry = 0; retry < 5 && !baselineOk; retry++) {
            try {
                utx.begin();
                svc.createFoo("cross-pod-test");
                for (int i = 0; i < 5; i++) {
                    svc.incrementBarCount("cross-pod-test");
                }
                utx.commit();
                baselineOk = true;
            } catch (Exception e) {
                System.out.println("Cross-pod baseline failed (retry " + retry + "): "
                        + e.getMessage());
                try { utx.rollback(); } catch (Exception ignored) {}
                svc = lookupServiceRemote();
                Thread.sleep(3000);
            }
        }
        assertTrue("Cross-pod baseline TX should succeed", baselineOk);

        int baselineCount = svc.getBarCount("cross-pod-test");
        System.out.println("Baseline barCount before scale-down: " + baselineCount);

        System.out.println("Scaling " + DEPLOYMENT + " to 1 replica");
        KubernetesHelper.scaleStatefulSet(NS, DEPLOYMENT, 1);
        KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 1);
        KubernetesHelper.waitForStatefulSetScaledDown(NS, DEPLOYMENT, 1, 180_000);
        Thread.sleep(5_000);

        svc = lookupServiceRemote();
        boolean singlePodOk = false;
        String lastError = "no attempts";
        for (int retry = 0; retry < 10 && !singlePodOk; retry++) {
            try {
                utx.begin();
                svc.incrementBarCount("cross-pod-test");
                utx.commit();
                singlePodOk = true;
            } catch (Exception e) {
                lastError = e.getClass().getName() + ": " + e.getMessage();
                System.out.println("Single-pod TX failed (retry " + retry + "): " + lastError);
                try { utx.rollback(); } catch (Exception ignored) {}
                svc = lookupServiceRemote();
                Thread.sleep(3000);
            }
        }
        assertTrue("Surviving pod should handle TX with shared JDBC store: " + lastError,
                singlePodOk);

        int survivorCount = svc.getBarCount("cross-pod-test");
        System.out.println("Surviving pod sees baseline data from shared store: barCount="
                + survivorCount);
        assertTrue("Surviving pod should see data persisted by both pods, got barCount="
                + survivorCount + " expected >=" + baselineCount,
                survivorCount >= baselineCount);

        System.out.println("Scaling " + DEPLOYMENT + " back to 2 replicas");
        KubernetesHelper.scaleStatefulSet(NS, DEPLOYMENT, 2);
        KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 2);
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);

        System.out.println("Re-deploying archive via management API");
        KubernetesHelper.redeployArchive(NS, DEPLOYMENT, DEPLOYMENT + ".jar", 2, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

        svc = lookupServiceRemote();
        boolean bothPodsOk = false;
        for (int retry = 0; retry < 10 && !bothPodsOk; retry++) {
            try {
                utx.begin();
                svc.createFoo("both-pods-verify");
                svc.incrementBarCount("both-pods-verify");
                utx.commit();
                bothPodsOk = true;
            } catch (Exception e) {
                System.out.println("Both-pods TX failed (retry " + retry + "): "
                        + e.getMessage());
                try { utx.rollback(); } catch (Exception ignored) {}
                svc = lookupServiceRemote();
                Thread.sleep(3000);
            }
        }
        assertTrue("Both pods should serve TX after scale-up", bothPodsOk);
        System.out.println("Cross-pod recovery with shared JDBC TX store verified");
    }

    private ServiceRemote lookupServiceRemote() throws Exception {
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
            return (ServiceRemote) ic.lookup("java:" + DEPLOYMENT + "/ServiceBean!"
                    + ServiceRemote.class.getName());
        });
    }

    private UserTransaction lookupUserTransaction() throws Exception {
        return (UserTransaction) new InitialContext().lookup("java:jboss/UserTransaction");
    }
}
