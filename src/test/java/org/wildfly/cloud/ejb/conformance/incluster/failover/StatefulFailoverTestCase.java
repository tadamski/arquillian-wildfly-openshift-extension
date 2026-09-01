package org.wildfly.cloud.ejb.conformance.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;

/**
 * Tests SFSB behavior under pod death with strict-routing proxy. The proxy
 * enforces fail-closed semantics: existing connections to a dead pod are
 * dropped with no silent reroute (prevents WFTXN0031). After pod recovery,
 * a fresh JNDI lookup restores service — new SFSB session, counter resets.
 */
@RunWith(Arquillian.class)
public class StatefulFailoverTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, StatefulIncrementorBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 20;
    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

    @Test
    @OperateOnDeployment("client")
    public void testFailover() throws Exception {
        Incrementor bean = lookupIncrementor("StatefulIncrementorBean", true);
        try {
            Result<Integer> result = bean.increment();
            String target = result.getNode();
            int count = 1;
            assertEquals(count++, result.getValue().intValue());

            System.out.println("SFSB initial target: " + target);

            for (int i = 0; i < COUNT; i++) {
                result = bean.increment();
                assertEquals(count++, result.getValue().intValue());
                assertEquals("Affinity lost on iteration " + i, target, result.getNode());
            }

            System.out.println("Deleting pod " + target);
            KubernetesHelper.deletePod(NS, target);
            KubernetesHelper.waitForPodTermination(NS, target, 60_000);

            // Strict proxy: old bean holds affinity token for dead pod — must fail-closed
            boolean failClosed = false;
            try {
                bean.increment();
            } catch (Exception e) {
                failClosed = true;
                System.out.println("Fail-closed as expected: " + e.getClass().getSimpleName());
            }
            assertTrue("Strict proxy must fail-closed when target pod is down", failClosed);

            // Wait for pod recovery and archive redeploy
            KubernetesHelper.waitForPodReady(NS, target, 120_000);
            KubernetesHelper.redeployArchiveOnPod(NS, "service", "service.jar",
                    target, PRINCIPAL, PASSWORD);
            Thread.sleep(3_000);

            // Fresh lookup — new SFSB session, counter resets
            Incrementor freshBean = lookupIncrementor("StatefulIncrementorBean", true);
            try {
                result = freshBean.increment();
                assertEquals("New SFSB session starts at 1", 1, result.getValue().intValue());
                String recoveryNode = result.getNode();
                System.out.println("Recovery target: " + recoveryNode);

                for (int i = 0; i < COUNT; i++) {
                    result = freshBean.increment();
                    assertEquals(i + 2, result.getValue().intValue());
                    assertEquals("Affinity lost after recovery on iteration " + i,
                            recoveryNode, result.getNode());
                }
            } finally {
                try { freshBean.remove(); } catch (Exception ignored) {}
            }
        } finally {
            try { bean.remove(); } catch (Exception ignored) {}
        }
    }

}
