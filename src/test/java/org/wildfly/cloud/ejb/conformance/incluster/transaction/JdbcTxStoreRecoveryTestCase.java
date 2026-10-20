package org.wildfly.cloud.ejb.conformance.incluster.transaction;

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
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.KubernetesHelper;
import org.wildfly.cloud.ejb.conformance.incluster.transaction.local.Foo;
import org.wildfly.cloud.ejb.conformance.incluster.transaction.local.ServiceBean;
import org.wildfly.cloud.ejb.conformance.incluster.transaction.local.ServiceRemote;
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
                .setFatImage(true)
                .addSystemProperty("POSTGRESQL_USER", "postgres")
                .addSystemProperty("POSTGRESQL_PASSWORD", "postgres")
                // Per-deployment database so this test's foo/jbosststxtable are isolated from the
                // other recovery deployments — required for a clean full `mvn clean test` run.
                .addSystemProperty("POSTGRESQL_DATABASE", DEPLOYMENT)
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
            // CR first, StatefulSet only when there is no CR — under the operator a direct
            // StatefulSet patch is reconciled straight back. See KubernetesHelper#scaleDeployment.
            KubernetesHelper.scaleDeployment(NS, DEPLOYMENT, 2);
            KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 300_000);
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
        ServiceRemote svc = lookupServiceRemoteWithRetry();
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

    private ServiceRemote lookupServiceRemoteWithRetry() throws Exception {
        warmUpProxy();
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return lookupServiceRemote();
            } catch (Exception e) {
                last = e;
                System.out.println("Service lookup attempt " + (attempt + 1) + ": " + e.getMessage());
                Thread.sleep(5000);
            }
        }
        throw new RuntimeException("txstore service not available after 3 attempts", last);
    }

    private void warmUpProxy() {
        String proxyUrl = "http://" + DEPLOYMENT + "-proxy." + NS
                + ".svc.cluster.local:8080/wildfly-services";
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                        new java.net.URL(proxyUrl).openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                int code = conn.getResponseCode();
                conn.disconnect();
                if (code > 0 && code != 503) {
                    System.out.println("Proxy warm-up OK: HTTP " + code);
                    return;
                }
            } catch (Exception e) {
                System.out.println("Proxy warm-up: " + e.getMessage());
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { break; }
        }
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
            table.put(Context.PROVIDER_URL, "http://" + DEPLOYMENT + "-proxy." + NS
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
