package org.wildfly.arquillian.openshift.incluster.failover;

import static org.junit.Assert.assertEquals;

import jakarta.ejb.NoSuchEJBException;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Verifies that a @Stateful(passivationCapable=false) bean does NOT failover
 * after pod death — the client must get NoSuchEJBException.
 */
@RunWith(Arquillian.class)
public class PassivationDisabledStatefulFailoverTestCase extends InClusterEjbAbstractTestCase {

    private static final int COUNT = 10;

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
            KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, target);
            KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, target, 60_000);

            try {
                bean.increment();
                throw new AssertionError(
                        "Expected NoSuchEJBException — passivationCapable=false bean must not failover");
            } catch (NoSuchEJBException expected) {
                System.out.println("Got expected NoSuchEJBException: " + expected.getMessage());
            }
        } finally {
            try {
                bean.remove();
            } catch (Exception ignored) {
            }
        }
    }
}
