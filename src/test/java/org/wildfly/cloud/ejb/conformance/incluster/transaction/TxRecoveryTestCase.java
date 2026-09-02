package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.conformance.incluster.failover.KubernetesHelper;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounter;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounterBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Verifies the transaction-subsystem preconditions that any StatefulSet-based
 * recovery depends on:
 * <ul>
 *   <li>each pod has a unique {@code node-identifier} (the operator injects
 *       {@code -Djboss.tx.node.id=$(POD_NAME)}, which the image's
 *       {@code ${jboss.tx.node.id:1}} expression resolves to the pod name), so
 *       the TX manager can attribute in-doubt branches to the pod that owns
 *       them; and</li>
 *   <li>the (default, file-based) object store is relative to
 *       {@code jboss.server.data.dir}, i.e. it lives on the pod's persistent
 *       PVC and survives a restart.</li>
 * </ul>
 * These are configuration assertions only. Because the file-based store lives
 * on a per-pod PVC, it cannot do cross-pod recovery — that limitation is
 * demonstrated by {@link FileStoreRecoveryLimitationTestCase} and solved by the
 * shared JDBC store in {@link JdbcTxStoreRecoveryTestCase}. Deterministic
 * mid-2PC crash recovery is proven in {@link JpaCrashRecoveryTestCase}.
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
