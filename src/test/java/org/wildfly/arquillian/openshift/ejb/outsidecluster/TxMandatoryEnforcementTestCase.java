package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounter;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests {@code @TransactionAttribute(MANDATORY)} enforcement
 * through the Route.  Calling a MANDATORY bean without a TX must throw
 * {@link EJBException}; calling it within a TX must succeed.
 */
@RunWith(Arquillian.class)
public class TxMandatoryEnforcementTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testMandatoryWithoutTxFails() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        try {
            bean.increment();
            fail("Expected EJBException when calling MANDATORY bean outside TX");
        } catch (EJBException expected) {
        }
    }

    @Test
    public void testMandatoryWithTxSucceeds() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> result = bean.increment();
            assertNotNull("Result should not be null", result);
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
    }

    @Test
    public void testMandatoryTxCommitAndRollbackCycle() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        Result<Integer> r1 = bean.increment();
        assertNotNull(r1);
        utx.commit();

        utx.begin();
        Result<Integer> r2 = bean.increment();
        assertNotNull(r2);
        utx.rollback();

        try {
            bean.increment();
            fail("Expected EJBException after rollback when calling without TX");
        } catch (EJBException expected) {
        }
    }
}
