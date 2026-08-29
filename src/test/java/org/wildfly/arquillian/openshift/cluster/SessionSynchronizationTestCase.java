package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.SessionSyncBeanRemote;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.cluster.bean.SessionSyncBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

/**
 * Tests SessionSynchronization callback delivery on a clustered SFSB
 * over EJB-over-HTTP (EJB §4.3.6).
 *
 * The spec mandates three callbacks on the SFSB instance:
 *
 *   afterBegin()        — called after TX is associated with the instance,
 *                         before any business method runs in that TX.
 *   beforeCompletion()  — called before TX commits (NOT called on rollback).
 *   afterCompletion(committed) — called after TX ends, regardless of outcome.
 *
 * Over HTTP on OpenShift these callbacks fire on the pod that owns the SFSB
 * instance — the TX is propagated as a subordinate to that pod and the
 * container drives the callbacks on the same thread as 2PC.
 *
 * Scenarios:
 * 1. Commit path: afterBegin + beforeCompletion + afterCompletion(COMMITTED).
 * 2. Rollback path: afterBegin + afterCompletion(ROLLEDBACK), no beforeCompletion.
 * 3. Multiple TX cycles: callbacks reset correctly between transactions.
 */
@RunWith(Arquillian.class)
public class SessionSynchronizationTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(SessionSyncBeanRemote.class, SessionSyncBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    // ── 1. Commit path ───────────────────────────────────────────────────────

    /**
     * On TX commit:
     *   afterBegin()       must be called (before the business method)
     *   beforeCompletion() must be called (before commit)
     *   afterCompletion()  must be called with STATUS_COMMITTED
     */
    @Test
    @OperateOnDeployment("client")
    public void testCallbacksOnCommit() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        UserTransaction utx = lookupUserTransaction();

        bean.reset();

        utx.begin();
        boolean committed = false;
        try {
            bean.doWork();

            // afterBegin must have fired as soon as the TX was associated
            assertTrue("afterBegin() must be called when TX begins on the SFSB",
                    bean.wasAfterBeginCalled().getValue());

            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }

        // After commit: beforeCompletion and afterCompletion(COMMITTED) must have fired
        assertTrue("beforeCompletion() must be called before TX commit",
                bean.wasBeforeCompletionCalled().getValue());

        int status = bean.getAfterCompletionStatus().getValue();
        assertEquals("afterCompletion() must be called with STATUS_COMMITTED after commit",
                Status.STATUS_COMMITTED, status);
    }

    // ── 2. Rollback path ─────────────────────────────────────────────────────

    /**
     * On TX rollback:
     *   afterBegin()       must be called
     *   beforeCompletion() must NOT be called (spec §4.3.6)
     *   afterCompletion()  must be called with STATUS_ROLLEDBACK
     */
    @Test
    @OperateOnDeployment("client")
    public void testCallbacksOnRollback() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        UserTransaction utx = lookupUserTransaction();

        bean.reset();

        utx.begin();
        try {
            bean.doWork();

            assertTrue("afterBegin() must be called when TX begins on the SFSB",
                    bean.wasAfterBeginCalled().getValue());
        } finally {
            utx.rollback();
        }

        // beforeCompletion must NOT have been called on rollback
        // (give a moment for afterCompletion to propagate back)
        assertTrue("beforeCompletion() must NOT be called on rollback",
                !bean.wasBeforeCompletionCalled().getValue());

        int status = bean.getAfterCompletionStatus().getValue();
        assertEquals("afterCompletion() must be called with STATUS_ROLLEDBACK after rollback",
                Status.STATUS_ROLLEDBACK, status);
    }

    // ── 3. Multiple TX cycles: callbacks reset between transactions ──────────

    /**
     * After the first TX completes, a second TX must trigger fresh callbacks.
     * The beforeCompletion flag from TX1 must not bleed into TX2's rollback.
     */
    @Test
    @OperateOnDeployment("client")
    public void testCallbacksResetBetweenTransactions() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        UserTransaction utx = lookupUserTransaction();

        // TX 1: commit
        bean.reset();
        utx.begin();
        boolean committed = false;
        try {
            bean.doWork();
            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }
        assertTrue("TX1: beforeCompletion must be called on commit",
                bean.wasBeforeCompletionCalled().getValue());
        assertEquals("TX1: afterCompletion status must be COMMITTED",
                Status.STATUS_COMMITTED, (int) bean.getAfterCompletionStatus().getValue());

        // TX 2: rollback — beforeCompletion must NOT fire
        utx.begin();
        try {
            bean.doWork();
        } finally {
            utx.rollback();
        }

        assertTrue("TX2: beforeCompletion must NOT be called on rollback",
                !bean.wasBeforeCompletionCalled().getValue());
        assertEquals("TX2: afterCompletion status must be ROLLEDBACK",
                Status.STATUS_ROLLEDBACK, (int) bean.getAfterCompletionStatus().getValue());
    }
}
