package org.wildfly.arquillian.openshift.incluster.transaction.affinity;

import static org.junit.Assert.assertEquals;

import jakarta.ejb.NoSuchEJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.incluster.failover.KubernetesHelper;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.IncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Mid-TX pod death must throw an exception — a transaction must NOT silently
 * failover to another pod, as that would violate ACID guarantees.
 */
@RunWith(Arquillian.class)
public class TransactionAffinityStatefulTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, StatefulIncrementorBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 10;

    @Test
    @OperateOnDeployment("client")
    public void testTxDoesNotFailover() throws Exception {
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        UserTransaction utx = lookupUserTransaction();

        try {
            Result<Integer> result = sfsb.increment();
            String target = result.getNode();
            assertEquals(1, result.getValue().intValue());
            System.out.println("SFSB target: " + target);

            for (int i = 0; i < COUNT; i++) {
                result = sfsb.increment();
                assertEquals(target, result.getNode());
            }

            utx.begin();
            try {
                result = sfsb.increment();
                assertEquals(target, result.getNode());
                System.out.println("In TX, calling on: " + result.getNode());

                System.out.println("Killing pod " + target + " mid-TX");
                KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, target);
                KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, target, 60_000);

                try {
                    sfsb.increment();
                    throw new AssertionError(
                            "Expected exception — TX must not silently failover to another pod");
                } catch (NoSuchEJBException expected) {
                    System.out.println("Got expected NoSuchEJBException mid-TX: " + expected.getMessage());
                } catch (Exception expected) {
                    System.out.println("Got expected exception mid-TX: "
                            + expected.getClass().getSimpleName() + ": " + expected.getMessage());
                }
            } finally {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }
}
