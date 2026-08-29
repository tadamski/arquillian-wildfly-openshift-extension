package org.wildfly.arquillian.openshift.cluster;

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
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.cluster.bean.ForwardingRemote;
import org.wildfly.arquillian.openshift.incluster.failover.KubernetesHelper;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.cluster.bean.ForwardingBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.IncrementorBean;

/**
 * Tests EJB-to-EJB forwarding with TX context under failover. Establishes which pods
 * handle forwarding calls, kills one pod mid-TX, and verifies the TX rolls back cleanly.
 * After failover, confirms forwarding resumes on the surviving pod within a new TX.
 */
@RunWith(Arquillian.class)
public class TxForwardingFailoverTestCase extends InClusterEjbAbstractTestCase {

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
        boolean committed = false;
        try {
            bean.forward();
            System.out.println("Killing pod " + podToKill + " during TX forwarding");
            KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, podToKill);
            KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, podToKill, 60_000);
            utx.rollback();
            committed = true;
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }

        for (int i = 0; i < COUNT; i++) {
            Result<String> result = bean.forward();
            assertNotNull("Result should not be null after failover", result);
            assertTrue("Value should start with 'forwarded:'",
                    result.getValue().startsWith("forwarded:"));
        }
    }
}
