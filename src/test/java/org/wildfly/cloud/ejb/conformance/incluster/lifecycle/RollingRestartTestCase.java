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
 * Tests service continuity during a rolling restart. Deletes pods one at a time
 * and verifies that EJB calls continue to succeed throughout, simulating what
 * happens during a rolling deployment or node maintenance.
 */
@RunWith(Arquillian.class)
public class RollingRestartTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 20;
    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

    @Test
    @OperateOnDeployment("client")
    public void testServiceContinuityDuringRollingRestart() throws Exception {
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
        System.out.println("Before rolling restart: " + uniqueBefore);
        assertTrue("Expected 2 pods before restart", uniqueBefore.size() >= 2);

        for (int pod = 0; pod < 2; pod++) {
            String podName = "service-" + pod;
            System.out.println("Rolling restart: deleting " + podName);
            KubernetesHelper.deletePod(NS, podName);
            KubernetesHelper.waitForPodTermination(NS, podName, 60_000);

            List<String> nodesDuring = new ArrayList<>();
            int retries = 0;
            for (int i = 0; i < COUNT; i++) {
                try {
                    Result<Integer> result = bean.increment();
                    assertNotNull("Call should succeed while " + podName + " restarts", result);
                    nodesDuring.add(result.getNode());
                } catch (Exception e) {
                    retries++;
                    System.out.println("Transient error during restart (retry " + retries + "): "
                            + e.getMessage());
                    i--;
                    Thread.sleep(2000);
                    if (retries > 10) {
                        throw new RuntimeException("Too many retries during rolling restart", e);
                    }
                    continue;
                }
                Thread.sleep(50);
            }
            System.out.println("During " + podName + " restart: " + new HashSet<>(nodesDuring)
                    + " (retries: " + retries + ")");

            KubernetesHelper.waitForPodReady(NS, podName, 120_000);
            KubernetesHelper.redeployArchiveOnPod(NS, "service", "service.jar", podName, PRINCIPAL, PASSWORD);
            Thread.sleep(3000);
        }

        Set<String> uniqueAfter = new HashSet<>();
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            uniqueAfter.clear();
            for (int i = 0; i < COUNT; i++) {
                try {
                    Result<Integer> result = bean.increment();
                    uniqueAfter.add(result.getNode());
                } catch (Exception e) {
                    System.out.println("Post-restart call failed: " + e.getMessage());
                }
                Thread.sleep(10);
            }
            if (uniqueAfter.size() >= 2) break;
            System.out.println("Only saw nodes " + uniqueAfter + ", waiting for second pod...");
            Thread.sleep(5000);
        }
        System.out.println("After rolling restart: " + uniqueAfter);
        assertTrue("Expected 2 pods after rolling restart", uniqueAfter.size() >= 2);
    }
}
