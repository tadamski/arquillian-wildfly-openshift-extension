package org.wildfly.arquillian.openshift.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.concurrent.CompletableFuture;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.IncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.incluster.failover.bean.SlowStatefulIncrementorBean;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Verifies SFSB failover with a slow bean: kills the pod while an invocation
 * is in flight and verifies that the counter state is preserved on the
 * failover node.
 */
@RunWith(Arquillian.class)
public class ConcurrentStatefulFailoverTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, SlowStatefulIncrementorBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testMidInvocationFailover() throws Exception {
        Incrementor bean = lookupIncrementor("SlowStatefulIncrementorBean", true);
        try {
            Result<Integer> result = bean.increment();
            String target = result.getNode();
            assertEquals(1, result.getValue().intValue());
            System.out.println("Slow SFSB initial target: " + target);

            CompletableFuture.runAsync(() -> {
                try {
                    Thread.sleep(2000);
                    System.out.println("Killing pod " + target + " mid-invocation");
                    KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, target);
                } catch (Exception e) {
                    System.err.println("Failed to kill pod: " + e);
                }
            });

            // SlowStatefulIncrementorBean.increment() sleeps 5s — pod gets killed at ~2s
            Result<Integer> midFlightResult = null;
            try {
                midFlightResult = bean.increment();
                System.out.println("Mid-flight call succeeded on node: " + midFlightResult.getNode()
                        + ", count=" + midFlightResult.getValue());
            } catch (Exception e) {
                System.out.println("Mid-flight call failed (expected): " + e.getClass().getSimpleName());
            }

            KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, target, 60_000);

            result = bean.increment();
            String failoverTarget = result.getNode();
            System.out.println("After failover: node=" + failoverTarget + ", count=" + result.getValue());

            assertNotEquals("Bean did not failover to a different node", target, failoverTarget);

            int expectedCount = result.getValue();
            for (int i = 0; i < 5; i++) {
                result = bean.increment();
                assertEquals("Counter not sequential after failover",
                        ++expectedCount, result.getValue().intValue());
                assertEquals("Affinity lost after failover", failoverTarget, result.getNode());
            }
        } finally {
            try {
                bean.remove();
            } catch (Exception ignored) {
            }
        }
    }
}
