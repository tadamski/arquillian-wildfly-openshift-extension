package org.wildfly.arquillian.openshift.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests SLSB failover after pod death. Confirms calls distribute across both pods,
 * kills one pod, then verifies all subsequent calls route to the surviving pod.
 */
@RunWith(Arquillian.class)
public class StatelessFailoverTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, StatelessIncrementorBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 20;

    @Test
    @OperateOnDeployment("client")
    public void testFailover() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);

        List<String> nodes = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodes.add(result.getNode());
            Thread.sleep(10);
        }

        Set<String> uniqueNodes = new HashSet<>(nodes);
        System.out.println("SLSB load distribution: " + nodes);
        assertTrue("Expected calls distributed across both pods, got: " + uniqueNodes,
                uniqueNodes.size() >= 2);

        String podToKill = nodes.get(0);
        String survivor = nodes.stream().filter(n -> !n.equals(podToKill)).findFirst()
                .orElseThrow(() -> new AssertionError("All calls went to same pod"));

        System.out.println("Deleting pod " + podToKill + ", expecting survivor " + survivor);
        KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, podToKill);
        KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, podToKill, 60_000);

        List<String> nodesAfterFailover = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodesAfterFailover.add(result.getNode());
        }

        System.out.println("SLSB after failover: " + nodesAfterFailover);
        assertEquals("All calls should go to survivor after failover",
                COUNT, Collections.frequency(nodesAfterFailover, survivor));
    }
}
