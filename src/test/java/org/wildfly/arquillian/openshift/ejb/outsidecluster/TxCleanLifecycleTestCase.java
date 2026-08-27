package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounter;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests clean TX lifecycle through the Route.
 * Verifies that commit→rollback→commit cycles leave no stale TX state.
 */
@RunWith(Arquillian.class)
public class TxCleanLifecycleTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testCommitRollbackCommitCycle() throws Exception {
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        Result<Integer> r1 = slsb.increment();
        assertNotNull(r1);
        utx.commit();

        utx.begin();
        Result<Integer> r2 = slsb.increment();
        assertNotNull(r2);
        utx.rollback();

        utx.begin();
        Result<Integer> r3 = slsb.increment();
        assertNotNull("Third TX after rollback should succeed (no stale state)", r3);
        utx.commit();
    }

    // wildfly-http-client does not reset TX-affinity context between independent
    // TX cycles: UT_BEGIN for cycle N registers the TX on node X; after commit/
    // rollback the affinity is not cleared, so cycle N+1's EJB call routed by
    // HAProxy to node Y triggers "Transaction affinity violated: expected X but
    // response came from Y".  This is a known protocol-level bug under active
    // development in wildfly-http-client; re-enable once the fix lands there.
    @Ignore("TX-affinity context leaks between cycles — wildfly-http-client bug, fix in progress")
    @Test
    public void testMandatoryBeanMultipleTxCycles() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        for (int i = 0; i < 3; i++) {
            utx.begin();
            Result<Integer> result = bean.increment();
            assertNotNull("Cycle " + i + " should succeed inside TX", result);
            if (i % 2 == 0) {
                utx.commit();
            } else {
                utx.rollback();
            }
        }
    }
}
