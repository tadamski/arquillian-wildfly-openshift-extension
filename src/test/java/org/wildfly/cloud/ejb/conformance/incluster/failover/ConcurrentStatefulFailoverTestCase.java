package org.wildfly.cloud.ejb.conformance.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CompletableFuture;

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
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.SlowStatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;

/**
 * Verifies SFSB behavior when a pod is killed mid-invocation under strict-routing
 * proxy. The in-flight call fails, the proxy denies subsequent calls to the dead
 * pod, and a fresh lookup after pod recovery restores service.
 */
@RunWith(Arquillian.class)
public class ConcurrentStatefulFailoverTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, SlowStatefulIncrementorBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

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
                    KubernetesHelper.deletePod(NS, target);
                } catch (Exception e) {
                    System.err.println("Failed to kill pod: " + e);
                }
            });

            // SlowStatefulIncrementorBean.increment() sleeps 5s — pod gets killed at ~2s
            try {
                bean.increment();
                System.out.println("Mid-flight call survived (pod killed after return)");
            } catch (Exception e) {
                System.out.println("Mid-flight call failed (expected): " + e.getClass().getSimpleName());
            }

            KubernetesHelper.waitForPodTermination(NS, target, 60_000);

            // Strict proxy: old bean holds dead-pod affinity — must fail-closed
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

            // Fresh lookup — new SFSB session
            Incrementor freshBean = lookupIncrementor("SlowStatefulIncrementorBean", true);
            try {
                result = freshBean.increment();
                assertEquals("New SFSB session starts at 1", 1, result.getValue().intValue());
                System.out.println("Recovery target: " + result.getNode());
            } finally {
                try { freshBean.remove(); } catch (Exception ignored) {}
            }
        } finally {
            try { bean.remove(); } catch (Exception ignored) {}
        }
    }
}
