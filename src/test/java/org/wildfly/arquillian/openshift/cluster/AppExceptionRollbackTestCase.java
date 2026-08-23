package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.transaction.RollbackException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.AppExceptionThrowerRemote;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackAppException;
import org.wildfly.arquillian.openshift.cluster.bean.TestAppException;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests @ApplicationException(rollback=true/false) behaviour over EJB-over-HTTP
 * (EJB spec §9.2.1).
 *
 * §9.2.1 distinguishes two cases:
 *
 *   rollback=false (default): the container propagates the exception to the
 *   client WITHOUT marking the TX rollback-only. The client may still commit.
 *
 *   rollback=true: the container marks the current CMT TX rollback-only BEFORE
 *   propagating the exception. The client's utx.commit() must throw
 *   RollbackException — the TX cannot be committed.
 *
 * Both cases must work correctly over an HTTP hop through HAProxy, where the
 * exception must be serialised, transferred, and reconstructed on the client
 * side with its @ApplicationException semantics preserved.
 *
 * Scenarios:
 *
 * 1. rollback=true: exception propagates to client AND TX is doomed.
 * 2. rollback=false: exception propagates to client AND TX is still committable.
 * 3. rollback=true exception caught, then another normal call — TX still doomed.
 */
@RunWith(Arquillian.class)
public class AppExceptionRollbackTestCase extends InClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    // ── 1. rollback=true: exception propagates, TX is doomed ────────────────

    /**
     * @ApplicationException(rollback=true) must both:
     *   a) Propagate the exception type unwrapped to the client.
     *   b) Mark the TX rollback-only so utx.commit() throws RollbackException.
     */
    @Test
    @OperateOnDeployment("client")
    public void testRollbackTrueExceptionDoomsTransaction() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            bean.throwRollbackAppException();
            fail("Expected RollbackAppException");
        } catch (RollbackAppException e) {
            // Exception propagated correctly — now verify the TX is doomed
            assertNotNull("Exception message should not be null", e.getMessage());
            try {
                utx.commit();
                fail("Expected RollbackException — TX must be doomed by rollback=true app exception");
            } catch (RollbackException expected) {
                // correct per §9.2.1
            } catch (Exception e2) {
                // also acceptable: any exception indicating the TX was rolled back
            }
        } finally {
            cleanupTransaction();
        }
    }

    // ── 2. rollback=false: exception propagates, TX survives ────────────────

    /**
     * @ApplicationException(rollback=false) (the default) must propagate the
     * exception unwrapped WITHOUT dooming the TX. The client may still commit.
     */
    @Test
    @OperateOnDeployment("client")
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
                // Exception propagated correctly
                assertNotNull(e.getMessage());
                // TX must NOT be doomed — commit must succeed
            }

            // Do more work in the same TX to confirm it's still alive
            bean.doWork();

            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }

    // ── 3. rollback=true exception caught; TX stays doomed ──────────────────

    /**
     * After catching a rollback=true exception, additional calls in the same
     * TX may succeed (the bean executes fine) but the TX is permanently doomed.
     * The client cannot rescue it by doing more work — commit must still throw.
     */
    @Test
    @OperateOnDeployment("client")
    public void testTxRemainsDoomedAfterRollbackTrueException() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            // First call: marks TX rollback-only and throws
            try {
                bean.throwRollbackAppException();
            } catch (RollbackAppException e) {
                // caught — TX is now doomed
            }

            // Second call: executes normally but TX is still doomed
            assertEquals("ok", bean.doWork().getValue());

            // TX cannot be committed
            try {
                utx.commit();
                fail("Expected RollbackException — TX must remain doomed");
            } catch (RollbackException expected) {
                // correct
            } catch (Exception e) {
                // acceptable
            }
        } finally {
            cleanupTransaction();
        }
    }
}
