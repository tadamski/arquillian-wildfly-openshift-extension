package org.wildfly.cloud.ejb.conformance.outsidecluster.stateful;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.Status;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SessionSyncBeanRemote;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SessionSyncBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Outside-cluster: verifies SessionSynchronization callbacks fire correctly for
 * a CMT SFSB accessed through the OpenShift Route (EJB §4.3.6).
 *
 * <p>Outside-cluster clients have no embedded TM and cannot drive 2PC as a TX
 * coordinator (see outside-cluster-tx-limitation.md).  Instead of wrapping calls
 * in a client-managed UserTransaction, each EJB call carries its own server-side
 * CMT REQUIRED transaction.  The complete callback sequence
 * (afterBegin → beforeCompletion → afterCompletion) fires within that single
 * server-side TX.</p>
 *
 * <p>State is read back through {@code getCallbackSnapshot()}, which is annotated
 * {@code @TransactionAttribute(NOT_SUPPORTED)}: it reads the recorded flags without
 * opening a new TX, so afterBegin() does not reset the state before the test can
 * inspect it.</p>
 */
@RunWith(Arquillian.class)
public class OutsideClusterSessionSynchronizationTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(SessionSyncBeanRemote.class, SessionSyncBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    /**
     * Commit path: the three callbacks must fire in order for a CMT TX that commits.
     * beforeCompletion() IS called before commit (EJB §4.3.6).
     * afterCompletion() is called with STATUS_COMMITTED.
     */
    @Test
    public void testSessionSyncCallbacksOnCommitThroughRoute() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        bean.reset();

        // REQUIRED CMT: container begins TX → afterBegin fires → doWork runs →
        // beforeCompletion fires → TX committed → afterCompletion(committed) fires.
        bean.doWork();

        // NOT_SUPPORTED: reads snapshot without starting a new TX.
        int[] snap = bean.getCallbackSnapshot().getValue();
        assertTrue("afterBegin() must fire", snap[0] == 1);
        assertTrue("beforeCompletion() must fire before commit", snap[1] == 1);
        assertEquals("afterCompletion() must report STATUS_COMMITTED",
                Status.STATUS_COMMITTED, snap[2]);
    }

    /**
     * Rollback path: afterBegin fires, beforeCompletion does NOT fire (EJB §4.3.6),
     * afterCompletion is called with STATUS_ROLLEDBACK.
     */
    @Test
    public void testSessionSyncCallbacksOnRollbackThroughRoute() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        bean.reset();

        // REQUIRED CMT: container begins TX → afterBegin fires → setRollbackOnly →
        // TX rolled back → afterCompletion(false) fires. beforeCompletion NOT called.
        try {
            bean.doWorkAndRollback();
        } catch (Exception ignored) {
            // EJBTransactionRolledbackException is expected when TX is rolled back
        }

        int[] snap = bean.getCallbackSnapshot().getValue();
        assertTrue("afterBegin() must fire", snap[0] == 1);
        assertFalse("beforeCompletion() must NOT fire on rollback (EJB §4.3.6)", snap[1] == 1);
        assertEquals("afterCompletion() must report STATUS_ROLLEDBACK",
                Status.STATUS_ROLLEDBACK, snap[2]);
    }

    /**
     * Callbacks reset correctly between TX cycles: commit followed by rollback
     * produces independent, correctly-initialised callback sequences (EJB §4.3.6).
     */
    @Test
    public void testCallbacksResetBetweenTransactions() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();

        // TX1 — commit path
        bean.reset();
        bean.doWork();
        int[] snap1 = bean.getCallbackSnapshot().getValue();
        assertTrue("TX1: afterBegin() must fire", snap1[0] == 1);
        assertTrue("TX1: beforeCompletion() must fire on commit", snap1[1] == 1);
        assertEquals("TX1: afterCompletion() must report STATUS_COMMITTED",
                Status.STATUS_COMMITTED, snap1[2]);

        // TX2 — rollback path; callbacks must reset from the previous cycle
        bean.reset();
        try {
            bean.doWorkAndRollback();
        } catch (Exception ignored) {}
        int[] snap2 = bean.getCallbackSnapshot().getValue();
        assertTrue("TX2: afterBegin() must fire", snap2[0] == 1);
        assertFalse("TX2: beforeCompletion() must NOT fire on rollback", snap2[1] == 1);
        assertEquals("TX2: afterCompletion() must report STATUS_ROLLEDBACK",
                Status.STATUS_ROLLEDBACK, snap2[2]);
    }
}
