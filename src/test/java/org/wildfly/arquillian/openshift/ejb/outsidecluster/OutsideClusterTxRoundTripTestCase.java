package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests client-side {@link UserTransaction} round-trip through the
 * OpenShift Route.
 *
 * <p>The {@code UserTransaction} is obtained remotely via the
 * wildfly-http-transaction-client.  The TX coordinator lives on the service pod.
 * This test verifies end-to-end commit, rollback, and lifecycle plumbing
 * rather than individual spec clauses.</p>
 */
@RunWith(Arquillian.class)
public class OutsideClusterTxRoundTripTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    /**
     * Full commit round-trip: begin → invoke → commit.
     * The coordinator endpoint is on the service pod; 2PC completes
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
                cleanupTransaction();
            }
        }
        assertTrue("TX commit must succeed", committed);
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
     * Multiple rollback cycles in sequence — confirms no stale TX state leaks
     * between calls when the coordinator is behind a route.
     */
    @Test
    public void testMultipleTxCyclesThroughRoute() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        for (int i = 0; i < 3; i++) {
            utx.begin();
            Result<Integer> result = bean.increment();
            assertNotNull("Cycle " + i + " result must not be null", result);
            utx.rollback();
        }
    }
}
