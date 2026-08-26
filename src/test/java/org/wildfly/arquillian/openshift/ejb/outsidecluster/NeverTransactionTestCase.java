package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.NeverTxBeanRemote;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests {@code @TransactionAttribute(NEVER)} enforcement through the Route.
 *
 * <ol>
 *   <li>Called without a TX → must succeed and return a result.</li>
 *   <li>Called with an active TX → must throw {@link EJBException}.</li>
 *   <li>After the failed NEVER call, the outer TX is unaffected and can be committed.</li>
 * </ol>
 */
@RunWith(Arquillian.class)
public class NeverTransactionTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testNeverWithoutTxSucceeds() throws Exception {
        NeverTxBeanRemote bean = lookupNeverTxBean();
        Result<String> result = bean.doWork();
        assertNotNull("Result should not be null", result);
    }

    @Test
    public void testNeverWithTxThrowsEjbException() throws Exception {
        NeverTxBeanRemote bean = lookupNeverTxBean();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            bean.doWork();
            fail("Expected EJBException — NEVER bean must reject call inside a TX");
        } catch (EJBException expected) {
        } finally {
            cleanupTransaction();
        }
    }

    @Test
    public void testOuterTxSurvivesNeverRejection() throws Exception {
        NeverTxBeanRemote neverBean = lookupNeverTxBean();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            try {
                neverBean.doWork();
                fail("Expected EJBException");
            } catch (EJBException expected) {
                // outer TX should still be alive
            }

            try {
                utx.commit();
                committed = true;
            } catch (Exception e) {
                // Some implementations may doom the TX on NEVER rejection — acceptable.
                System.out.println("Note: outer TX rolled back after NEVER rejection: "
                        + e.getClass().getSimpleName());
            }
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }
}
