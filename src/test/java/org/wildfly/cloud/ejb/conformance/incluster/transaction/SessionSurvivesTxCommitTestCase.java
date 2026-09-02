package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertEquals;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests that SFSB session state (counter) survives a UserTransaction commit.
 * Establishes a session before the TX, increments within the TX, then continues
 * incrementing after commit. Expects the counter to remain sequential and the
 * SFSB to stay pinned to the same node throughout.
 */
@RunWith(Arquillian.class)
public class SessionSurvivesTxCommitTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testSessionSurvivesTxCommit() throws Exception {
        cleanupTransaction();
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        UserTransaction utx = lookupUserTransaction();
        int expectedCount = 0;

        try {
            // Establish SFSB session before TX to set NodeAffinity on the proxy.
            // First-call-inside-TX hits an NPE in HttpStickinessHelper.addEncodedSessionID
            // because the proxy still has URIAffinity and the HAProxy hostname has no session ID.
            Result<Integer> result = sfsb.increment();
            String target = result.getNode();
            expectedCount++;
            assertEquals(expectedCount, result.getValue().intValue());

            utx.begin();
            boolean committed = false;
            try {
                for (int i = 0; i < 4; i++) {
                    result = sfsb.increment();
                    expectedCount++;
                    assertEquals(expectedCount, result.getValue().intValue());
                    assertEquals("In-TX: affinity lost", target, result.getNode());
                }
                utx.commit();
                committed = true;

                for (int i = 0; i < 5; i++) {
                    result = sfsb.increment();
                    expectedCount++;
                    assertEquals("Counter discontinuity after TX commit",
                            expectedCount, result.getValue().intValue());
                    assertEquals("Post-TX: session affinity lost after TX commit",
                            target, result.getNode());
                }
            } finally {
                if (!committed) {
                    try { utx.rollback(); } catch (Exception ignored) {}
                }
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }
}
