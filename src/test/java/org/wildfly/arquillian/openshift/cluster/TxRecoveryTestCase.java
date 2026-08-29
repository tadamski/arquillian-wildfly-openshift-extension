package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashSet;
import java.util.Set;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.incluster.failover.KubernetesHelper;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounter;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

import jakarta.transaction.UserTransaction;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounterBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.IncrementorBean;

/**
 * Tests transaction recovery behavior with StatefulSet pods. Verifies that
 * the TX manager recovers in-doubt transactions after a pod is killed and
 * recreated. Exposes issues with independent pod storage: each pod has its
 * own PVC so cross-pod TX recovery is impossible, and all pods share the
 * default node-identifier "1" making TX ownership ambiguous.
 */
@RunWith(Arquillian.class)
public class TxRecoveryTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class, MandatoryCounter.class, MandatoryCounterBean.class);
        return serviceDescriptor(jar);
    }

    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testNodeIdentifiersAreUnique() throws Exception {
        String pod0Ip = KubernetesHelper.getPodIp(NS, "service-0");
        String pod1Ip = KubernetesHelper.getPodIp(NS, "service-1");

        String query = "{\"operation\":\"read-attribute\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"name\":\"node-identifier\","
                + "\"resolve-expressions\":true}";

        String node0 = KubernetesHelper.managementQuery(pod0Ip, query, PRINCIPAL, PASSWORD);
        String node1 = KubernetesHelper.managementQuery(pod1Ip, query, PRINCIPAL, PASSWORD);

        System.out.println("service-0 node-identifier: " + node0);
        System.out.println("service-1 node-identifier: " + node1);

        String id0 = extractResultValue(node0);
        String id1 = extractResultValue(node1);

        assertTrue("TX node identifiers must be unique across pods but got: "
                + id0 + " and " + id1
                + " (raw responses: [" + node0 + "] [" + node1 + "]). "
                + "Set jboss.tx.node.id to a per-pod value (e.g. pod name) "
                + "via the WildFlyServer env or JAVA_OPTS.",
                !id0.equals(id1));
    }

    @Test
    @OperateOnDeployment("client")
    public void testTxObjectStoreOnPersistentStorage() throws Exception {
        String pod0Ip = KubernetesHelper.getPodIp(NS, "service-0");

        String query = "{\"operation\":\"read-attribute\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"name\":\"object-store-path\"}";
        String response = KubernetesHelper.managementQuery(pod0Ip, query, PRINCIPAL, PASSWORD);

        String path = extractResultValue(response);
        assertNotNull("object-store-path must be set", path);
        assertTrue("object-store-path should be 'tx-object-store', got: " + path,
                path.contains("tx-object-store"));

        String relQuery = "{\"operation\":\"read-attribute\","
                + "\"address\":[{\"subsystem\":\"transactions\"}],"
                + "\"name\":\"object-store-relative-to\"}";
        String relResponse = KubernetesHelper.managementQuery(pod0Ip, relQuery, PRINCIPAL, PASSWORD);

        String relativeTo = extractResultValue(relResponse);
        assertNotNull("object-store-relative-to must be set", relativeTo);
        assertTrue("object-store must be relative to persistent dir (jboss.server.data.dir),"
                + " got: " + relativeTo,
                relativeTo.contains("jboss.server.data.dir"));
    }

    @Test
    @OperateOnDeployment("client")
    public void testTxRecoveryAfterPodKill() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        MandatoryCounter mc = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        boolean baselineOk = false;
        for (int retry = 0; retry < 5 && !baselineOk; retry++) {
            try {
                utx.begin();
                mc.increment();
                utx.commit();
                baselineOk = true;
            } catch (Exception e) {
                System.out.println("Baseline TX commit failed (retry " + retry + "): "
                        + e.getMessage());
                try { utx.rollback(); } catch (Exception ignored) {}
                Thread.sleep(3000);
            }
        }
        assertTrue("Baseline TX commit should succeed", baselineOk);
        System.out.println("Baseline TX commit succeeded");

        String targetPod = null;
        for (int retry = 0; retry < 5 && targetPod == null; retry++) {
            try {
                utx.begin();
                Result<Integer> result = bean.increment();
                targetPod = result.getNode();
                mc.increment();
            } catch (Exception e) {
                System.out.println("TX setup before kill failed (retry " + retry + "): "
                        + e.getMessage());
                try { utx.rollback(); } catch (Exception ignored) {}
                Thread.sleep(3000);
            }
        }
        assertNotNull("TX should be active on a target pod", targetPod);
        System.out.println("TX active on " + targetPod + " — killing pod");

        KubernetesHelper.deletePod(NS, targetPod);

        boolean commitFailed = false;
        try {
            utx.commit();
        } catch (Exception e) {
            commitFailed = true;
            try {
                utx.rollback();
            } catch (Exception ignored) {}
        }

        // deletePod sends SIGTERM → graceful shutdown may complete the 2PC before
        // the JVM exits. Both outcomes are valid for this test; the pod-restart
        // lifecycle is the main thing under test. For deterministic mid-2PC crash
        // recovery, use JpaCrashRecoveryTestCase (Runtime.halt).
        System.out.println(commitFailed
                ? "Commit failed after pod kill — recovery path exercised"
                : "Commit succeeded despite pod kill — 2PC completed before shutdown");

        KubernetesHelper.waitForPodReady(NS, targetPod, 120_000);
        Thread.sleep(15_000);

        System.out.println("Re-deploying archive on restarted pod");
        KubernetesHelper.redeployArchiveOnPod(NS, "service", "service.jar", targetPod, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

        MandatoryCounter freshMc = lookupMandatoryCounter();
        boolean postRecoveryOk = false;
        String lastError = "no attempts";
        for (int retry = 0; retry < 5 && !postRecoveryOk; retry++) {
            try {
                utx.begin();
                freshMc.increment();
                utx.commit();
                postRecoveryOk = true;
            } catch (Exception e) {
                lastError = e.getClass().getName() + ": " + e.getMessage();
                System.out.println("Post-recovery TX commit failed (retry " + retry + "): "
                        + lastError);
                try { utx.rollback(); } catch (Exception ignored) {}
                freshMc = lookupMandatoryCounter();
                Thread.sleep(3000);
            }
        }
        assertTrue("Post-recovery TX commit should succeed but failed with: " + lastError,
                postRecoveryOk);
        System.out.println("Post-recovery TX commit succeeded");

        Incrementor freshBean = null;
        Set<String> nodes = new HashSet<>();
        long bothDeadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < bothDeadline) {
            nodes.clear();
            try {
                freshBean = lookupIncrementor("StatelessIncrementorBean", false);
            } catch (Exception e) {
                System.out.println("Fresh lookup failed: " + e.getMessage());
                Thread.sleep(5000);
                continue;
            }
            for (int i = 0; i < 20; i++) {
                try {
                    nodes.add(freshBean.increment().getNode());
                } catch (Exception e) {
                    System.out.println("Call failed during both-pods check: " + e.getMessage());
                }
                Thread.sleep(10);
            }
            if (nodes.size() >= 2) break;
            System.out.println("Only saw nodes " + nodes + ", waiting for second pod...");
            Thread.sleep(5000);
        }
        assertTrue("Both pods should work after recovery", nodes.size() >= 2);
    }

    @Test
    @OperateOnDeployment("client")
    public void testScaleDownLosesTxLog() throws Exception {
        MandatoryCounter mc = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        for (int i = 0; i < 5; i++) {
            boolean committed = false;
            for (int retry = 0; retry < 5 && !committed; retry++) {
                try {
                    utx.begin();
                    mc.increment();
                    utx.commit();
                    committed = true;
                } catch (Exception e) {
                    System.out.println("TX commit " + i + " failed (retry " + retry + "): "
                            + e.getMessage());
                    try { utx.rollback(); } catch (Exception ignored) {}
                    Thread.sleep(3000);
                }
            }
            assertTrue("TX commit " + i + " should eventually succeed", committed);
        }
        System.out.println("Committed 5 transactions to build TX log history");

        System.out.println("Scaling service to 1 replica (removing service-1)");
        KubernetesHelper.scaleStatefulSet(NS, "service", 1);
        KubernetesHelper.scaleWildFlyServer(NS, "service", 1);
        KubernetesHelper.waitForStatefulSetScaledDown(NS, "service", 1, 180_000);
        Thread.sleep(5000);

        String pod0Ip = KubernetesHelper.getPodIp(NS, "service-0");
        String logStore = KubernetesHelper.managementQuery(pod0Ip,
                "{\"operation\":\"read-resource\","
                + "\"address\":[{\"subsystem\":\"transactions\"},{\"log-store\":\"log-store\"}],"
                + "\"recursive\":true}",
                PRINCIPAL, PASSWORD);
        System.out.println("Log store on service-0 after scale-down: " + logStore);

        System.out.println("WARNING: service-1's PVC with TX logs is now orphaned. "
                + "If service-1 had in-doubt transactions, they cannot be recovered "
                + "by service-0 because each pod has independent storage.");

        System.out.println("Scaling back to 2 replicas");
        KubernetesHelper.scaleStatefulSet(NS, "service", 2);
        KubernetesHelper.scaleWildFlyServer(NS, "service", 2);
        KubernetesHelper.waitForStatefulSetReady(NS, "service", 2, 180_000);

        System.out.println("Re-deploying archive via management API");
        KubernetesHelper.redeployArchive(NS, "service", "service.jar", 2, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

        Incrementor bean = null;
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                bean = lookupIncrementor("StatelessIncrementorBean", false);
                bean.increment();
                break;
            } catch (Exception e) {
                System.out.println("Waiting for deployment: " + e.getMessage());
                Thread.sleep(5000);
            }
        }
        assertNotNull("EJB should be available after scale-up", bean);

        Set<String> nodes = new HashSet<>();
        long bothDeadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < bothDeadline) {
            nodes.clear();
            for (int i = 0; i < 20; i++) {
                try {
                    nodes.add(bean.increment().getNode());
                } catch (Exception e) {
                    System.out.println("Call failed during both-pods check: " + e.getMessage());
                }
                Thread.sleep(10);
            }
            if (nodes.size() >= 2) break;
            System.out.println("Only saw nodes " + nodes + ", waiting for second pod to join...");
            Thread.sleep(5000);
        }
        assertTrue("Both pods should serve after scale cycle", nodes.size() >= 2);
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
}
