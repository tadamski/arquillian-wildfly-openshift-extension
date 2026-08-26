package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounter;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests sequential TX independence through the Route.
 *
 * <p>Each TX must start clean with no leaked state from previous transactions.
 * The in-cluster version also validates per-TX pod pinning; that topology
 * assertion is omitted here — pod names are not observable from outside.</p>
 */
@RunWith(Arquillian.class)
public class SequentialTxIndependenceTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testSequentialTxIndependence() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        MandatoryCounter mandatory = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        for (int t = 0; t < 5; t++) {
            utx.begin();
            boolean committed = false;
            try {
                // Do work in the TX
                Result<Integer> r1 = slsb.increment();
                assertNotNull("TX " + t + ": increment must succeed", r1);

                Result<Integer> r2 = mandatory.increment();
                assertNotNull("TX " + t + ": mandatory increment must succeed inside TX", r2);

                utx.commit();
                committed = true;
            } finally {
                if (!committed) {
                    try { utx.rollback(); } catch (Exception ignored) {}
                }
            }

            // After commit: MANDATORY call without TX must fail — confirming no TX leaked
            boolean threw = false;
            try {
                mandatory.increment();
            } catch (Exception e) {
                threw = true;
            }
            assertNotNull("Post-TX: no TX should be active — MANDATORY must fail", threw ? "" : null);
        }
    }
}
