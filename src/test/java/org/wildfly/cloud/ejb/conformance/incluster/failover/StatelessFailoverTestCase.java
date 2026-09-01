package org.wildfly.cloud.ejb.conformance.incluster.failover;

import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;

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
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;

/**
 * Tests SLSB service recovery after pod death with strict-routing proxy.
 * Confirms calls distribute across both pods, kills one pod, waits for
 * recovery, then verifies load distribution is restored via fresh lookup.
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
    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

    @Test
    @OperateOnDeployment("client")
    public void testFailover() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);

        Set<String> uniqueNodes = new HashSet<>();
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            uniqueNodes.add(result.getNode());
            Thread.sleep(10);
        }
        System.out.println("SLSB load distribution: " + uniqueNodes);
        assertTrue("Expected calls distributed across both pods, got: " + uniqueNodes,
                uniqueNodes.size() >= 2);

        String podToKill = uniqueNodes.iterator().next();
        System.out.println("Deleting pod " + podToKill);
        KubernetesHelper.deletePod(NS, podToKill);
        KubernetesHelper.waitForPodTermination(NS, podToKill, 60_000);

        // Wait for pod recovery and archive redeploy
        KubernetesHelper.waitForPodReady(NS, podToKill, 120_000);
        KubernetesHelper.redeployArchiveOnPod(NS, "service", "service.jar",
                podToKill, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

        // Fresh lookup — both pods should serve again
        bean = lookupIncrementor("StatelessIncrementorBean", false);
        Set<String> nodesAfter = new HashSet<>();
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            nodesAfter.clear();
            for (int i = 0; i < COUNT; i++) {
                try {
                    Result<Integer> result = bean.increment();
                    nodesAfter.add(result.getNode());
                } catch (Exception e) {
                    System.out.println("Post-recovery call failed: " + e.getMessage());
                }
                Thread.sleep(10);
            }
            if (nodesAfter.size() >= 2) break;
            System.out.println("Only one pod responding: " + nodesAfter + ", waiting...");
            Thread.sleep(5_000);
        }
        System.out.println("SLSB after recovery: " + nodesAfter);
        assertTrue("Expected calls on both pods after recovery", nodesAfter.size() >= 2);
    }
}
