package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertEquals;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests that SFSB session state (counter) survives a
 * {@link UserTransaction} commit through the Route.
 *
 * <p>The in-cluster version also asserts node pinning (same pod before and
 * after TX). That assertion is omitted here — pod names are not observable
 * from outside the cluster.  The counter-monotonicity assertion remains
 * as the primary correctness check.</p>
 */
@RunWith(Arquillian.class)
public class SessionSurvivesTxCommitTestCase extends OutsideClusterEjbAbstractTestCase {

    @Test
    public void testSessionSurvivesTxCommit() throws Exception {
        cleanupTransaction();
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        UserTransaction utx = lookupUserTransaction();
        int expectedCount = 0;

        try {
            // Establish SFSB session before TX to seed affinity on the proxy.
            Result<Integer> result = sfsb.increment();
            expectedCount++;
            assertEquals(expectedCount, result.getValue().intValue());

            utx.begin();
            boolean committed = false;
            try {
                for (int i = 0; i < 4; i++) {
                    result = sfsb.increment();
                    expectedCount++;
                    assertEquals("In-TX: counter discontinuity",
                            expectedCount, result.getValue().intValue());
                }
                utx.commit();
                committed = true;

                for (int i = 0; i < 5; i++) {
                    result = sfsb.increment();
                    expectedCount++;
                    assertEquals("Post-TX: counter discontinuity after commit",
                            expectedCount, result.getValue().intValue());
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
