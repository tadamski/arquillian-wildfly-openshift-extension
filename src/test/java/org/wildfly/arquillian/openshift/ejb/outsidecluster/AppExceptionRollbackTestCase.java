package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.transaction.RollbackException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.AppExceptionThrowerRemote;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackAppException;
import org.wildfly.arquillian.openshift.cluster.bean.TestAppException;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests {@code @ApplicationException(rollback=true/false)} behaviour
 * through the Route (EJB spec §9.2.1).
 *
 * <ol>
 *   <li>{@code rollback=true}: exception propagates to client AND TX is doomed.</li>
 *   <li>{@code rollback=false}: exception propagates to client AND TX is still committable.</li>
 *   <li>{@code rollback=true} exception caught, then another normal call — TX stays doomed.</li>
 * </ol>
 */
@RunWith(Arquillian.class)
public class AppExceptionRollbackTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testRollbackTrueExceptionDoomsTransaction() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            bean.throwRollbackAppException();
            fail("Expected RollbackAppException");
        } catch (RollbackAppException e) {
            assertNotNull(e.getMessage());
            try {
                utx.commit();
                fail("Expected RollbackException — TX must be doomed by rollback=true exception");
            } catch (RollbackException expected) {
            } catch (Exception e2) {
                // any indication the TX was rolled back is acceptable
            }
        } finally {
            cleanupTransaction();
        }
    }

    @Test
    public void testRollbackFalseExceptionLeavesTransactionAlive() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            try {
                bean.throwDefaultAppException();
                fail("Expected TestAppException");
            } catch (TestAppException e) {
                assertNotNull(e.getMessage());
            }

            bean.doWork();

            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }

    @Test
    public void testTxRemainsDoomedAfterRollbackTrueException() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            try {
                bean.throwRollbackAppException();
            } catch (RollbackAppException e) {
                // caught — TX is now doomed
            }

            assertEquals("ok", bean.doWork().getValue());

            try {
                utx.commit();
                fail("Expected RollbackException — TX must remain doomed");
            } catch (RollbackException expected) {
            } catch (Exception e) {
                // acceptable
            }
        } finally {
            cleanupTransaction();
        }
    }
}
