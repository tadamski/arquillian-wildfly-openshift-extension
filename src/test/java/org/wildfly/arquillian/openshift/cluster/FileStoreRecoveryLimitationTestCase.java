package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertTrue;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Ignore;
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
 * Demonstrates that file-based TX store on StatefulSet cannot do cross-pod
 * recovery. Each pod's TX logs live on its own PVC — if a pod is scaled away
 * while it has in-doubt TXs, no other pod can recover them.
 *
 * This is the negative test that motivates using JDBC TX store.
 *
 * TODO: Test premise broken — postgresql-default-datasource is non-XA.
 * WildFly uses LRCO (Last Resource Commit Optimization): PostgreSQL is
 * committed BEFORE XA resources, so data is already visible before the
 * CrashXAResource halt. No XA-prepared state to recover.
 * Options to fix:
 *   A. Configure an XA PostgreSQL datasource (proper 2PC)
 *   B. Redesign to test TX log locality directly (log-store entries
 *      exist only on the pod that created them)
 *   C. Drop this test — the limitation is real but not testable with
 *      non-XA datasources
 */
@Ignore("postgresql-default-datasource is non-XA — LRCO commits data before crash, no XA-prepared state to recover")
@RunWith(Arquillian.class)
public class FileStoreRecoveryLimitationTestCase {

    private static final String NS = Constants.OPENSHIFT_NAMESPACE;
    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";
    private static final String DEPLOYMENT = "filestore";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(FileStoreRecoveryLimitationTestCase.class);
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

    @Deployment(name = "filestore")
    public static WildFlyServerDescriptor filestore() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, DEPLOYMENT + ".jar");
        jar.addClasses(CrashRemote.class, CrashServiceBean.class, CrashXAResource.class, Foo.class);
        jar.addAsManifestResource("persistence.xml");
        return new WildFlyServerDescriptor(jar)
                .addLayers("postgresql-default-datasource")
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD)
                // NO setJdbcTxStore — file-based store is the default
                .addSystemProperty("POSTGRESQL_USER", "postgres")
                .addSystemProperty("POSTGRESQL_PASSWORD", "postgres")
                .addSystemProperty("POSTGRESQL_DATABASE", "postgres")
                .addSystemProperty("POSTGRESQL_HOST", "postgres." + NS + ".svc.cluster.local");
    }

    @After
    public void cleanup() {
        try {
            KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 2);
            KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);
        } catch (Exception ignored) {}
    }

    @Test
    @OperateOnDeployment("client")
    public void testFileStoreCannotRecoverAcrossPods() throws Exception {
        // Baseline: verify pod-1 is reachable and JPA works
        CrashRemote pod1Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-1");
        pod1Svc.persist("filestore-baseline");
        assertTrue("Baseline should work on pod-1",
                pod1Svc.getBarCount("filestore-baseline") == 1);

        // Crash pod-1 mid-2PC — JPA resource is prepared but not committed.
        // TX log is written to PVC-1 (file-based store).
        boolean crashed = false;
        try {
            pod1Svc.persistAndCrash("filestore-orphan");
        } catch (Exception e) {
            crashed = true;
        }
        assertTrue("persistAndCrash should cause a communication failure", crashed);

        // Scale down to 1 IMMEDIATELY — before pod-1 restarts and recovers.
        // This orphans PVC-1 with its TX log.
        // Generous timeout: the operator may need to reconcile the crashed pod
        // before processing the scale-down.
        KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 1);
        KubernetesHelper.waitForStatefulSetScaledDown(NS, DEPLOYMENT, 1, 300_000);
        Thread.sleep(10_000);

        // Pod-0 cannot access PVC-1's TX log. The data should NOT be recovered.
        CrashRemote pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
        int barCount = -1;
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                barCount = pod0Svc.getBarCount("filestore-orphan");
                break;
            } catch (Exception e) {
                Thread.sleep(5_000);
                pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
            }
        }

        // This is the key assertion: file-based store CANNOT do cross-pod recovery
        assertTrue("File-based store: pod-0 must NOT recover pod-1's in-doubt TX"
                + " (no access to PVC-1), got barCount=" + barCount,
                barCount == -1);

        // Scale back to 2 — pod-1 restarts with PVC-1 and should recover its own TX
        KubernetesHelper.scaleWildFlyServer(NS, DEPLOYMENT, 2);
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 180_000);
        Thread.sleep(15_000);

        // Verify recovery via pod-0: both pods share the same PostgreSQL.
        // We read from pod-0 because pod-1's recovery manager is stuck in a
        // loop on the non-recoverable CrashXAResource entry, making its EJB
        // endpoint unresponsive. The data can only appear in the database
        // after pod-1's recovery manager commits the PostgreSQL XA branch.
        pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
        int recoveredCount = -1;
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                recoveredCount = pod0Svc.getBarCount("filestore-orphan");
                if (recoveredCount >= 0) {
                    break;
                }
            } catch (Exception e) {
                Thread.sleep(10_000);
                pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
            }
            Thread.sleep(10_000);
        }

        assertTrue("File-based store: pod-1 SHOULD recover its own TX after restart"
                + " (same PVC), got barCount=" + recoveredCount,
                recoveredCount == 1);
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
}
