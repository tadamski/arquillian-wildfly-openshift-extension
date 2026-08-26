package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests that client-side {@link UserTransaction} commit and rollback
 * work correctly when propagated through the OpenShift Route.
 *
 * <p>This is a focused outside-cluster-specific test that validates the full
 * TX round-trip: the {@code UserTransaction} is obtained remotely (from the
 * wildfly-http-transaction-client via the route), the TX coordinator lives on
 * the service pod, and 2PC callbacks travel back through the route.  The test
 * verifies the end-to-end plumbing rather than individual spec clauses.</p>
 */
@RunWith(Arquillian.class)
public class OutsideClusterTxRoundTripTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    /**
     * Full commit round-trip: begin → invoke → commit.
     * The coordinator endpoint is on the service pod; 2PC must complete
     * through the route without error.
     */
    @Test
    public void testTxCommitRoundTripThroughRoute() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> result = bean.increment();
            assertNotNull("Result must not be null", result);

            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
    }

    /**
     * Full rollback round-trip: begin → invoke → rollback.
     * Confirms the rollback message travels back cleanly through the route.
     */
    @Test
    public void testTxRollbackRoundTripThroughRoute() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Integer> result = bean.increment();
            assertNotNull("Result must not be null", result);
        } finally {
            utx.rollback();
        }
    }

    /**
     * Multiple commit/rollback cycles in sequence — confirms no stale TX
     * state leaks between calls when the coordinator is behind a route.
     */
    @Test
    public void testMultipleTxCyclesThroughRoute() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        for (int i = 0; i < 3; i++) {
            utx.begin();
            Result<Integer> result = bean.increment();
            assertNotNull("Cycle " + i + " result must not be null", result);
            if (i % 2 == 0) {
                utx.commit();
            } else {
                utx.rollback();
            }
        }
    }
}
