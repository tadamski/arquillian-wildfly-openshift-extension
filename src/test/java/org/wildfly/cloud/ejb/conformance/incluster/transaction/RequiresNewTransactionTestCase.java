package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.UUID;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RequiresNewCounterRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RequiresNewCounterBean;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerBean;

/**
 * Tests REQUIRES_NEW transaction semantics over EJB-over-HTTP (EJB §8.6.3.4).
 *
 * The spec mandates that when a caller's active transaction enters a
 * REQUIRES_NEW bean:
 *   1. The container suspends the caller's transaction.
 *   2. A brand-new transaction is started for the bean invocation.
 *   3. After the method returns the inner transaction is committed (or rolled
 *      back if setRollbackOnly() was called).
 *   4. The caller's original transaction is resumed, unaffected.
 *
 * Over EJB-over-HTTP on OpenShift these suspend/resume steps cross an HTTP
 * hop through HAProxy and can interact with TX-affinity cookie management —
 * the outer TX must maintain its pod affinity before and after the inner call.
 *
 * Test scenarios:
 *
 * 1. REQUIRES_NEW with no outer TX: straightforward inner commit, result
 *    visible outside.
 *
 * 2. REQUIRES_NEW inside an outer TX (commit path): inner TX commits
 *    independently; outer TX also commits.  Both the outer EJB call and the
 *    inner call succeed.  Verifies the suspend/resume round-trip.
 *
 * 3. REQUIRES_NEW inner rollback inside an outer TX: inner TX is marked
 *    rollback-only so its work is undone, but the outer TX must remain active
 *    and committable.  The outer TX must NOT be marked rollback-only as a
 *    side-effect of the inner rollback.
 *
 * 4. Affinity check: the outer TX must keep routing SLSB calls to the same
 *    pod after the REQUIRES_NEW call returns, confirming the TX-affinity
 *    cookie was not leaked or reset by the inner TX's HTTP exchange.
 */
@RunWith(Arquillian.class)
public class RequiresNewTransactionTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(RequiresNewCounterRemote.class, RequiresNewCounterBean.class, TransactionCheckerRemote.class, TransactionCheckerBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    // ── 1. No outer TX ──────────────────────────────────────────────────────

    /**
     * REQUIRES_NEW with no caller TX: the inner transaction is started, the
     * method executes, and the transaction is committed.  The result is
     * immediately visible.
     */
    @Test
    @OperateOnDeployment("client")
    public void testRequiresNewWithoutOuterTx() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();

        Result<Integer> result = bean.incrementAndCommit();

        assertNotNull("Result should not be null", result);
        assertNotNull("Node should not be null", result.getNode());
        assertTrue("Counter should be >= 1 after commit", result.getValue() >= 1);
    }

    // ── 2. Outer TX commit + inner REQUIRES_NEW commit ──────────────────────

    /**
     * An outer UserTransaction is active when the REQUIRES_NEW bean is called.
     * The container must suspend the outer TX for the duration of the inner
     * call, then resume it.  Both transactions commit independently.
     * The outer TX commit must succeed (it was not tainted by the inner TX).
     * Server-side: TransactionChecker verifies the outer TX committed.
     */
    @Test
    @OperateOnDeployment("client")
    public void testRequiresNewInsideOuterTxBothCommit() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();
        TransactionCheckerRemote checker = lookupTransactionChecker();
        UserTransaction utx = lookupUserTransaction();

        String txKey = UUID.randomUUID().toString();
        utx.begin();
        boolean committed = false;
        try {
            checker.registerForCurrentTx(txKey);

            // Call into REQUIRES_NEW — suspends outer TX, starts inner TX,
            // commits inner TX, resumes outer TX.
            Result<Integer> innerResult = bean.incrementAndCommit();
            assertNotNull("Inner result should not be null", innerResult);
            assertNotNull("Inner node should not be null", innerResult.getNode());

            // Outer TX is still active and must accept further work.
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

        int[] outcome = new int[3];
        for (int i = 0; i < 20; i++) {
            outcome = checker.getOutcome(txKey);
            if (outcome[1] > 0) break;
        }
        assertTrue("Outer TX must see beforeCompletion on server", outcome[0] >= 1);
        assertTrue("Outer TX must see afterCompletion(COMMITTED) on server", outcome[1] >= 1);
        assertTrue("Outer TX must not see rollback", outcome[2] == 0);
    }

    // ── 3. Outer TX commit + inner REQUIRES_NEW rollback ────────────────────

    /**
     * The inner REQUIRES_NEW transaction rolls back (via setRollbackOnly).
     * Per EJB §8.6.3.4 the inner rollback must NOT propagate to the caller's
     * transaction.  The outer TX must remain active and committable after the
     * inner call returns (even though the inner TX rolled back).
     * Server-side: TransactionChecker verifies the outer TX committed despite
     * inner rollback.
     */
    @Test
    @OperateOnDeployment("client")
    public void testRequiresNewInnerRollbackDoesNotAffectOuterTx() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();
        TransactionCheckerRemote checker = lookupTransactionChecker();
        UserTransaction utx = lookupUserTransaction();

        String txKey = UUID.randomUUID().toString();
        utx.begin();
        boolean committed = false;
        try {
            checker.registerForCurrentTx(txKey);

            // Inner TX is marked rollback-only and rolls back silently.
            Result<Integer> innerResult = bean.incrementAndRollback();
            assertNotNull("Result should be returned even though inner TX rolled back",
                    innerResult);

            // The outer TX must still be alive and usable — not contaminated
            // by the inner rollback.
            Result<Integer> followUp = bean.incrementAndCommit();
            assertNotNull("Outer TX should still be active; follow-up call must succeed",
                    followUp);

            // Must not throw RollbackException — outer TX was never marked rollback-only.
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }

        int[] outcome = new int[3];
        for (int i = 0; i < 20; i++) {
            outcome = checker.getOutcome(txKey);
            if (outcome[1] > 0) break;
        }
        assertTrue("Outer TX must commit despite inner rollback", outcome[1] >= 1);
        assertTrue("Outer TX must not see rollback", outcome[2] == 0);
    }

    // ── 4. TX-affinity is preserved around the REQUIRES_NEW call ────────────

    /**
     * TX affinity for the outer UserTransaction must be maintained across the
     * REQUIRES_NEW hop.  The SLSB calls before and after the inner call must
     * all route to the same pod that was selected when the outer TX began —
     * the inner TX's HTTP exchange must not reset the outer TX's affinity cookie.
     * Server-side: TransactionChecker verifies the outer TX committed.
     */
    @Test
    @OperateOnDeployment("client")
    public void testOuterTxAffinityPreservedAroundRequiresNew() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();
        TransactionCheckerRemote checker = lookupTransactionChecker();
        UserTransaction utx = lookupUserTransaction();

        String txKey = UUID.randomUUID().toString();
        utx.begin();
        boolean committed = false;
        try {
            checker.registerForCurrentTx(txKey);

            // First call establishes the outer TX's pod affinity.
            Result<Integer> first = bean.incrementAndCommit();
            assertNotNull(first);
            String outerNode = first.getNode();
            assertNotNull("Outer TX node should not be null", outerNode);

            // Inner REQUIRES_NEW call — the container suspends the outer TX and
            // routes the inner call (possibly to a different pod), then resumes.
            Result<Integer> inner = bean.incrementAndCommit();
            assertNotNull(inner);

            // After resume, the next call in the outer TX must go back to the
            // same pod that was pinned before the REQUIRES_NEW.
            Result<Integer> afterInner = bean.getCount();
            assertNotNull(afterInner);

            // The outer TX affinity must not have been displaced by the inner call.
            assertEquals(
                    "TX affinity must be preserved across REQUIRES_NEW — outer TX must"
                    + " resume on the same pod",
                    outerNode, afterInner.getNode());

            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }

        int[] outcome = new int[3];
        for (int i = 0; i < 20; i++) {
            outcome = checker.getOutcome(txKey);
            if (outcome[1] > 0) break;
        }
        assertTrue("Outer TX must see afterCompletion(COMMITTED) on server", outcome[1] >= 1);
    }
}
