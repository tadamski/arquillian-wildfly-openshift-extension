package org.wildfly.cloud.ejb.conformance.incluster.lifecycle;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.conformance.incluster.failover.KubernetesHelper;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests Distributed Name Registry cleanup when all cluster nodes leave and rejoin.
 * Scales the service StatefulSet from 2 to 0 (all nodes leave), then back to 2.
 * Verifies that JNDI lookups work correctly after the cluster reforms and that
 * stale DNR entries from the previous incarnation don't cause issues.
 */
@RunWith(Arquillian.class)
public class DnrCleanupTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 20;

    @Test
    @OperateOnDeployment("client")
    public void testLookupAfterFullClusterRestart() throws Exception {
        Incrementor bean = null;
        long initDeadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < initDeadline) {
            try {
                bean = lookupIncrementor("StatelessIncrementorBean", false);
                bean.increment();
                break;
            } catch (Exception e) {
                System.out.println("Waiting for service deployment to become available: " + e.getMessage());
                Thread.sleep(5000);
            }
        }
        if (bean == null) {
            throw new RuntimeException("Service deployment not available after 60s");
        }

        List<String> nodesBefore = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodesBefore.add(result.getNode());
            Thread.sleep(10);
        }
        Set<String> uniqueBefore = new HashSet<>(nodesBefore);
        System.out.println("Nodes before scale-down: " + uniqueBefore);
        assertTrue("Expected 2 pods before scale-down, got: " + uniqueBefore,
                uniqueBefore.size() >= 2);

        // Scale through whatever owns the pods. scaleDeployment tries the WildFlyServer
        // CR first and only falls back to the StatefulSet on HTTP 404 (no CR, i.e. the
        // Helm provisioner). The order is load-bearing: when the operator is running it
        // owns the StatefulSet, so patching the STS directly races the CR and gets
        // reverted (scaled back up), deadlocking the transition.
        System.out.println("Scaling service to 0 replicas");
        KubernetesHelper.scaleDeployment(Constants.OPENSHIFT_NAMESPACE, "service", 0);
        KubernetesHelper.waitForStatefulSetScaledDown(Constants.OPENSHIFT_NAMESPACE, "service", 0, 300_000);

        Thread.sleep(5000);

        System.out.println("Scaling service back to 2 replicas");
        KubernetesHelper.scaleDeployment(Constants.OPENSHIFT_NAMESPACE, "service", 2);
        KubernetesHelper.waitForStatefulSetReady(Constants.OPENSHIFT_NAMESPACE, "service", 2, 300_000);

        System.out.println("Re-deploying archive via management API");
        KubernetesHelper.redeployArchive(Constants.OPENSHIFT_NAMESPACE, "service", "service.jar",
                2, PRINCIPAL, PASSWORD);
        Thread.sleep(3000);

        Incrementor beanAfter = null;
        long lookupDeadline = System.currentTimeMillis() + 120_000;
        while (System.currentTimeMillis() < lookupDeadline) {
            try {
                beanAfter = lookupIncrementor("StatelessIncrementorBean", false);
                beanAfter.increment();
                break;
            } catch (Exception e) {
                System.out.println("Waiting for deployment to become available: " + e.getMessage());
                Thread.sleep(5000);
            }
        }
        if (beanAfter == null) {
            throw new RuntimeException("EJB lookup failed after cluster restart within 120s");
        }

        List<String> nodesAfter = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = beanAfter.increment();
            assertNotNull("Result should not be null after cluster restart", result);
            nodesAfter.add(result.getNode());
            Thread.sleep(10);
        }
        Set<String> uniqueAfter = new HashSet<>(nodesAfter);
        System.out.println("Nodes after scale-up: " + uniqueAfter);
        assertTrue("Expected 2 pods after cluster restart, got: " + uniqueAfter,
                uniqueAfter.size() >= 2);
    }
}
