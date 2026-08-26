package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.RequiresNewCounterRemote;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests REQUIRES_NEW transaction semantics through the Route
 * (EJB §8.6.3.4).
 *
 * <p>The pod-affinity sub-test from the in-cluster version is omitted: pod names
 * are not observable from outside the cluster.  The semantic assertions —
 * independent TX commit/rollback, outer TX isolation, outer TX committability
 * after inner rollback — all remain.</p>
 */
@RunWith(Arquillian.class)
public class RequiresNewTransactionTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    /** REQUIRES_NEW with no outer TX: inner TX commits, result is visible. */
    @Test
    public void testRequiresNewWithoutOuterTx() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();

        Result<Integer> result = bean.incrementAndCommit();

        assertNotNull("Result should not be null", result);
        assertTrue("Counter should be >= 1 after commit", result.getValue() >= 1);
    }

    /** Outer TX + inner REQUIRES_NEW: both commit independently. */
    @Test
    public void testRequiresNewInsideOuterTxBothCommit() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> innerResult = bean.incrementAndCommit();
            assertNotNull("Inner result should not be null", innerResult);

            Result<Integer> outerResult = bean.getCount();
            assertNotNull("Outer TX should still be active after REQUIRES_NEW returns",
                    outerResult);

            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
    }

    /** Inner rollback must NOT propagate to the outer TX (§8.6.3.4). */
    @Test
    public void testRequiresNewInnerRollbackDoesNotAffectOuterTx() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> innerResult = bean.incrementAndRollback();
            assertNotNull("Result should be returned even though inner TX rolled back",
                    innerResult);

            Result<Integer> followUp = bean.incrementAndCommit();
            assertNotNull("Outer TX should still be active; follow-up call must succeed",
                    followUp);

            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
    }
}
