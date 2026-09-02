package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.UUID;

import jakarta.transaction.RollbackException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AppExceptionThrowerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RollbackAppException;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TestAppException;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerRemote;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AppExceptionThrowerBean;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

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
 * Server-side TX outcomes are verified via TransactionChecker — the singleton
 * records Synchronization callbacks so we can confirm the server actually
 * committed or rolled back.
 *
 * Scenarios:
 *
 * 1. rollback=true: exception propagates to client AND TX is doomed.
 * 2. rollback=false: exception propagates to client AND TX is still committable.
 * 3. rollback=true exception caught, then another normal call — TX still doomed.
 */
@RunWith(Arquillian.class)
public class AppExceptionRollbackTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(AppExceptionThrowerRemote.class, AppExceptionThrowerBean.class, RollbackAppException.class, TestAppException.class, TransactionCheckerRemote.class, TransactionCheckerBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    // ── 1. rollback=true: exception propagates, TX is doomed ────────────────

    /**
     * @ApplicationException(rollback=true) must both:
     *   a) Propagate the exception type unwrapped to the client.
     *   b) Mark the TX rollback-only so utx.commit() throws RollbackException.
     * Server-side: TransactionChecker verifies afterCompletion(ROLLEDBACK).
     */
    @Test
    @OperateOnDeployment("client")
    public void testRollbackTrueExceptionDoomsTransaction() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        TransactionCheckerRemote checker = lookupTransactionChecker();
        UserTransaction utx = lookupUserTransaction();

        String txKey = UUID.randomUUID().toString();
        utx.begin();
        try {
            checker.registerForCurrentTx(txKey);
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

        int[] outcome = new int[3];
        for (int i = 0; i < 20; i++) {
            outcome = checker.getOutcome(txKey);
            if (outcome[2] > 0) break;
        }
        assertTrue("Server must see afterCompletion(ROLLEDBACK)", outcome[2] >= 1);
        assertTrue("Server must not see commit", outcome[1] == 0);
    }

    // ── 2. rollback=false: exception propagates, TX survives ────────────────

    /**
     * @ApplicationException(rollback=false) (the default) must propagate the
     * exception unwrapped WITHOUT dooming the TX. The client may still commit.
     * Server-side: TransactionChecker verifies afterCompletion(COMMITTED).
     */
    @Test
    @OperateOnDeployment("client")
    public void testRollbackFalseExceptionLeavesTransactionAlive() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        TransactionCheckerRemote checker = lookupTransactionChecker();
        UserTransaction utx = lookupUserTransaction();

        String txKey = UUID.randomUUID().toString();
        utx.begin();
        boolean committed = false;
        try {
            checker.registerForCurrentTx(txKey);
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

        int[] outcome = new int[3];
        for (int i = 0; i < 20; i++) {
            outcome = checker.getOutcome(txKey);
            if (outcome[1] > 0) break;
        }
        assertTrue("Server must see beforeCompletion", outcome[0] >= 1);
        assertTrue("Server must see afterCompletion(COMMITTED)", outcome[1] >= 1);
        assertTrue("Server must not see rollback", outcome[2] == 0);
    }

    // ── 3. rollback=true exception caught; TX stays doomed ──────────────────

    /**
     * After catching a rollback=true exception, additional calls in the same
     * TX may succeed (the bean executes fine) but the TX is permanently doomed.
     * The client cannot rescue it by doing more work — commit must still throw.
     * Server-side: TransactionChecker verifies afterCompletion(ROLLEDBACK).
     */
    @Test
    @OperateOnDeployment("client")
    public void testTxRemainsDoomedAfterRollbackTrueException() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        TransactionCheckerRemote checker = lookupTransactionChecker();
        UserTransaction utx = lookupUserTransaction();

        String txKey = UUID.randomUUID().toString();
        utx.begin();
        try {
            checker.registerForCurrentTx(txKey);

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

        int[] outcome = new int[3];
        for (int i = 0; i < 20; i++) {
            outcome = checker.getOutcome(txKey);
            if (outcome[2] > 0) break;
        }
        assertTrue("Server must see afterCompletion(ROLLEDBACK)", outcome[2] >= 1);
        assertTrue("Server must not see commit", outcome[1] == 0);
    }
}
