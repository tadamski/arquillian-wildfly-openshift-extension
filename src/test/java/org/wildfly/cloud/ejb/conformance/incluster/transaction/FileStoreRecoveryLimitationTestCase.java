package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;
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
 * Characterises the file-based TX store on a StatefulSet: each pod's TX logs
 * live on its OWN PVC, so an in-doubt TX can only ever be recovered by the pod
 * that owns the PVC — never by a peer.
 *
 * The test proves this in two complementary steps:
 *   1. Structural — the transactions subsystem's object store is relative to
 *      {@code jboss.server.data.dir} (the pod's PVC), i.e. there is no shared
 *      object store a peer could read. This is the per-PVC witness that makes
 *      cross-pod recovery impossible with a file store.
 *   2. Behavioural — after a pod crashes mid-2PC, the StatefulSet restarts it
 *      with the same PVC and it self-recovers its own in-doubt TX from its own
 *      file-store log. This is unique coverage: the JDBC-store test only
 *      exercises the shared-store recovery path.
 *
 * There is deliberately NO scale-down. Orphaning a pod to observe the negative
 * ("a peer fails to recover") is unwinnable on a StatefulSet — the controller
 * always restarts the crashed pod, which self-recovers within seconds, before
 * any peer could act. The negative is therefore asserted structurally (step 1)
 * rather than by racing the controller.
 *
 * Uses an XA datasource so PostgreSQL participates in real 2PC — without XA,
 * LRCO commits data before the crash, making the test premise invalid.
 */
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
                .setXaDatasource(true)
                .setFatImage(true)
                .setDeactivateTransactionRecovery(true)
                // NO setJdbcTxStore — file-based store is the default
                .addSystemProperty("POSTGRESQL_USER", "postgres")
                .addSystemProperty("POSTGRESQL_PASSWORD", "postgres")
                // Per-deployment database so this test's foo table is isolated from the other
                // recovery deployments — required for a clean full `mvn clean test` run.
                .addSystemProperty("POSTGRESQL_DATABASE", DEPLOYMENT)
                .addSystemProperty("POSTGRESQL_HOST", "postgres." + NS + ".svc.cluster.local");
    }

    @After
    public void cleanup() {
        // No scale-down happens in this test, so there is nothing to scale back —
        // the crashed pod is restarted in-place by the StatefulSet. Best-effort DB
        // cleanup only (runs client-side, so it may be a no-op; unique per-run names
        // in the test body are what actually guarantee isolation across runs).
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
    public void testFileStoreSelfRecoversFromOwnPvc() throws Exception {
        // Unique per-run suffix: the shared PostgreSQL `foo` table persists across
        // runs (the postgres pod is not recycled between runs, and the @After DB
        // cleanup runs client-side where it cannot reach the cluster), so fixed
        // names could produce stale-row false positives.
        String run = "-" + System.currentTimeMillis();

        // 1. STRUCTURAL witness — the object store is relative to
        //    jboss.server.data.dir, i.e. it lives on the pod's OWN PVC. There is no
        //    shared object store, so no peer can read another pod's in-doubt TX log.
        //    This is the file-store limitation, asserted directly rather than by
        //    racing the StatefulSet controller (which always restarts the pod).
        String pod0Ip = KubernetesHelper.getPodIp(NS, DEPLOYMENT + "-0");
        String relResponse = KubernetesHelper.managementQuery(pod0Ip,
                "{\"operation\":\"read-attribute\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"name\":\"object-store-relative-to\"}",
                PRINCIPAL, PASSWORD);
        String relativeTo = extractResultValue(relResponse);
        assertNotNull("object-store-relative-to must be set", relativeTo);
        assertTrue("File store must live on the pod's own PVC (object store relative"
                + " to jboss.server.data.dir), got: " + relativeTo,
                relativeTo.contains("jboss.server.data.dir"));

        // 2. Baseline — pod-1 is reachable and JPA works.
        CrashRemote pod1Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-1");
        pod1Svc.persist("filestore-baseline" + run);
        assertTrue("Baseline should work on pod-1",
                pod1Svc.getBarCount("filestore-baseline" + run) == 1);

        // 3. Crash pod-1 mid-2PC — the PostgreSQL XA branch is prepared but not
        //    committed; the TX log is written to pod-1's own PVC file store.
        String orphan = "filestore-orphan" + run;
        boolean crashed = false;
        try {
            pod1Svc.persistAndCrash(orphan);
        } catch (Exception e) {
            crashed = true;
        }
        assertTrue("persistAndCrash should cause a communication failure", crashed);

        // 4. The StatefulSet restarts pod-1 in-place with the SAME PVC. On startup,
        //    pod-1's recovery manager reads its file-store log and commits the
        //    prepared PostgreSQL branch — self-recovery from its own PVC.
        Thread.sleep(2_000);
        KubernetesHelper.waitForStatefulSetReady(NS, DEPLOYMENT, 2, 300_000);
        Thread.sleep(5_000);

        // 5. Verify recovery via pod-0 — both pods share the same PostgreSQL, so the
        //    recovered row is visible there. We read from pod-0 because pod-1's
        //    recovery manager loops on the non-recoverable CrashXAResource branch,
        //    which can leave its EJB endpoint briefly unresponsive.
        CrashRemote pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
        int recoveredCount = -1;
        for (int attempt = 0; attempt < 40; attempt++) {
            try {
                recoveredCount = pod0Svc.getBarCount(orphan);
                if (recoveredCount >= 0) {
                    break;
                }
            } catch (Exception e) {
                Thread.sleep(5_000);
                pod0Svc = lookupCrashRemoteOnPod(DEPLOYMENT + "-0");
            }
            Thread.sleep(5_000);
        }

        assertTrue("File-based store: pod-1 must recover its OWN in-doubt TX from its"
                + " own PVC after restart, got barCount=" + recoveredCount,
                recoveredCount == 1);
    }

    private static String extractResultValue(String json) {
        int idx = json.indexOf("\"result\"");
        if (idx < 0) return json;
        idx = json.indexOf(':', idx + 8);
        if (idx < 0) return json;
        idx++;
        while (idx < json.length() && json.charAt(idx) == ' ') idx++;
        if (idx < json.length() && json.charAt(idx) == '"') {
            int start = idx + 1;
            int end = json.indexOf('"', start);
            return end > start ? json.substring(start, end) : json;
        }
        int start = idx;
        int end = start;
        while (end < json.length() && json.charAt(end) != ',' && json.charAt(end) != '}') {
            end++;
        }
        return json.substring(start, end).trim();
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
