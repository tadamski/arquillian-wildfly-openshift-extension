package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ForwardingRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.KubernetesHelper;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ForwardingBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests EJB-to-EJB forwarding with TX context under pod death. Establishes which
 * pods handle forwarding calls, kills one pod and rolls back the TX, then after
 * pod recovery confirms forwarding resumes via fresh lookup.
 */
@RunWith(Arquillian.class)
public class TxForwardingFailoverTestCase extends InClusterEjbAbstractTestCase {

    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(ForwardingRemote.class, ForwardingBean.class, Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 10;

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testForwardingWithTxUnderFailover() throws Exception {
        ForwardingRemote bean = lookupForwardingBean();

        List<String> nodes = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            Result<String> result = bean.forward();
            nodes.add(result.getNode());
        }

        Set<String> uniqueNodes = new HashSet<>(nodes);
        assertTrue("Expected calls on at least 2 pods, got: " + uniqueNodes,
                uniqueNodes.size() >= 2);

        String podToKill = nodes.get(0);

        UserTransaction utx = lookupUserTransaction();
        utx.begin();
        boolean rolledBack = false;
        try {
            bean.forward();
            System.out.println("Killing pod " + podToKill + " during TX forwarding");
            KubernetesHelper.deletePod(NS, podToKill);
            KubernetesHelper.waitForPodTermination(NS, podToKill, 60_000);
            utx.rollback();
            rolledBack = true;
        } finally {
            if (!rolledBack) {
                cleanupTransaction();
            }
        }

        // Wait for pod recovery and archive redeploy
        KubernetesHelper.waitForPodReady(NS, podToKill, 120_000);
        KubernetesHelper.redeployArchiveOnPod(NS, "service", "service.jar",
                podToKill, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

        // Fresh lookup — forwarding should work again
        bean = lookupForwardingBean();
        for (int i = 0; i < COUNT; i++) {
            Result<String> result = bean.forward();
            assertNotNull("Result should not be null after recovery", result);
            assertTrue("Value should start with 'forwarded:'",
                    result.getValue().startsWith("forwarded:"));
        }
    }
}
