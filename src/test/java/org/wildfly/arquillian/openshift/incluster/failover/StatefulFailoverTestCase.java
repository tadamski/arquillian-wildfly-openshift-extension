package org.wildfly.arquillian.openshift.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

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
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests SFSB failover after pod death. Establishes session affinity with 20 calls,
 * kills the target pod, then verifies the counter state is preserved on the
 * failover node and affinity sticks to the new pod for subsequent calls.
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
            KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, target);
            KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, target, 60_000);

            result = bean.increment();
            String failoverTarget = result.getNode();
            System.out.println("Failover target: " + failoverTarget);

            assertEquals(count++, result.getValue().intValue());
            assertNotEquals("Bean did not failover to a different node", target, failoverTarget);

            for (int i = 0; i < COUNT; i++) {
                result = bean.increment();
                assertEquals(count++, result.getValue().intValue());
                assertEquals("Affinity lost after failover on iteration " + i,
                        failoverTarget, result.getNode());
            }
        } finally {
            try {
                bean.remove();
            } catch (Exception ignored) {
            }
        }
    }

}
