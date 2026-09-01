package org.wildfly.cloud.ejb.conformance.incluster.transaction.affinity;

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
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.KubernetesHelper;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;

/**
 * Mid-TX pod death must NOT silently failover to another pod (that would violate
 * ACID guarantees). The checkable strict-proxy (B2) property is on <em>node
 * identity</em>, not merely "did an exception fly": a call after the target pod
 * dies may legitimately throw, or — during the brief L4 health-detection window —
 * still return on the correct-but-terminating node; the only violation is coming
 * back on a <em>different</em> node.
 *
 * <p>Runs on its own {@code txaffinity} deployment, deliberately NOT the shared
 * {@code service} one: the setup lookup must be reliable and not subject to
 * another class's provisioning/teardown of {@code service}.
 */
@RunWith(Arquillian.class)
public class TransactionAffinityStatefulTestCase extends InClusterEjbAbstractTestCase {

    private static final String DEPLOYMENT = "txaffinity";

    @Deployment(name = "txaffinity")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, DEPLOYMENT + ".jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, StatefulIncrementorBean.class, Result.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    private static final int COUNT = 10;

    @Test
    @OperateOnDeployment("client")
    public void testTxDoesNotFailover() throws Exception {
        Incrementor sfsb = lookupIncrementor(DEPLOYMENT, "StatefulIncrementorBean", true);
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
                    Result<Integer> afterKill = sfsb.increment();
                    // The call returned instead of throwing. That is only acceptable if it came
                    // back on the SAME (correct-but-terminating) node — the strict proxy may still
                    // route to the owner during the ~2s L4 health-detection window. Returning on a
                    // DIFFERENT node means the TX silently failed over: a B2 violation. This
                    // assertion throws AssertionError (not caught below), failing the test hard.
                    assertEquals("Mid-TX call after pod death must not silently failover to a"
                            + " different node", target, afterKill.getNode());
                    System.out.println("Mid-TX call returned on same (terminating) node: "
                            + afterKill.getNode());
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
