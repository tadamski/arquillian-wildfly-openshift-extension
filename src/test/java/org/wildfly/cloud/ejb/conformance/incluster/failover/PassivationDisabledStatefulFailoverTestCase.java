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
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.PassivationDisabledStatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;

/**
 * Verifies that a @Stateful(passivationCapable=false) bean session is lost
 * after pod death. Under strict-routing proxy, the connection to the dead pod
 * is dropped (fail-closed). After pod recovery, the old session is gone —
 * passivation-disabled means no Infinispan replication.
 */
@RunWith(Arquillian.class)
public class PassivationDisabledStatefulFailoverTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, PassivationDisabledStatefulIncrementorBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 10;
    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

    @Test
    @OperateOnDeployment("client")
    public void testNoFailover() throws Exception {
        Incrementor bean = lookupIncrementor("PassivationDisabledStatefulIncrementorBean", true);
        try {
            Result<Integer> result = bean.increment();
            String target = result.getNode();
            int count = 1;
            assertEquals(count++, result.getValue().intValue());

            System.out.println("PassivationDisabled SFSB target: " + target);

            for (int i = 0; i < COUNT; i++) {
                result = bean.increment();
                assertEquals(count++, result.getValue().intValue());
                assertEquals("Affinity lost on iteration " + i, target, result.getNode());
            }

            System.out.println("Deleting pod " + target);
            KubernetesHelper.deletePod(NS, target);
            KubernetesHelper.waitForPodTermination(NS, target, 60_000);

            // Strict proxy: connection to dead pod is dropped — no reroute
            boolean failClosed = false;
            try {
                bean.increment();
            } catch (Exception e) {
                failClosed = true;
                System.out.println("Fail-closed as expected: " + e.getClass().getSimpleName());
            }
            assertTrue("Strict proxy must fail-closed when target pod is down", failClosed);

            // Wait for pod recovery — same pod name under StatefulSet
            KubernetesHelper.waitForPodReady(NS, target, 120_000);
            KubernetesHelper.redeployArchiveOnPod(NS, "service", "service.jar",
                    target, PRINCIPAL, PASSWORD);
            Thread.sleep(3_000);

            // Fresh lookup — new session, counter resets (state not replicated)
            Incrementor freshBean = lookupIncrementor("PassivationDisabledStatefulIncrementorBean", true);
            try {
                result = freshBean.increment();
                assertEquals("Session state lost — counter must restart at 1", 1,
                        result.getValue().intValue());
                System.out.println("New session on " + result.getNode() + " after pod recovery");
            } finally {
                try { freshBean.remove(); } catch (Exception ignored) {}
            }
        } finally {
            try { bean.remove(); } catch (Exception ignored) {}
        }
    }
}
