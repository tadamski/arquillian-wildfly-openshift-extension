package org.wildfly.cloud.ejb.conformance.incluster.lifecycle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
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
 * Tests graceful server suspend/resume via the WildFly management API. Suspends
 * one pod, verifies no new EJB requests reach the suspended pod, then resumes
 * and verifies traffic returns to both pods.
 */
@RunWith(Arquillian.class)
public class SuspendResumeTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 20;

    @Test
    @OperateOnDeployment("client")
    public void testSuspendAndResume() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);

        List<String> nodes = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodes.add(result.getNode());
            Thread.sleep(10);
        }

        Set<String> uniqueNodes = new HashSet<>(nodes);
        assertTrue("Expected calls on at least 2 pods, got: " + uniqueNodes,
                uniqueNodes.size() >= 2);

        String podToSuspend = nodes.get(0);
        String activeNode = nodes.stream().filter(n -> !n.equals(podToSuspend)).findFirst()
                .orElseThrow(() -> new AssertionError("All calls went to same pod"));

        System.out.println("Suspending pod " + podToSuspend);
        String podIp = KubernetesHelper.getPodIp(Constants.OPENSHIFT_NAMESPACE, podToSuspend);
        KubernetesHelper.managementOp(podIp, "suspend", PRINCIPAL, PASSWORD);

        Thread.sleep(3000);

        List<String> nodesWhileSuspended = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodesWhileSuspended.add(result.getNode());
        }

        System.out.println("Nodes during suspend: " + nodesWhileSuspended);
        assertEquals("All calls should go to active pod during suspend",
                COUNT, Collections.frequency(nodesWhileSuspended, activeNode));

        System.out.println("Resuming pod " + podToSuspend);
        KubernetesHelper.managementOp(podIp, "resume", PRINCIPAL, PASSWORD);

        Thread.sleep(3000);

        List<String> nodesAfterResume = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodesAfterResume.add(result.getNode());
            Thread.sleep(10);
        }

        Set<String> nodesAfterResumeSet = new HashSet<>(nodesAfterResume);
        System.out.println("Nodes after resume: " + nodesAfterResume);
        assertTrue("Expected calls on both pods after resume, got: " + nodesAfterResumeSet,
                nodesAfterResumeSet.size() >= 2);
    }
}
