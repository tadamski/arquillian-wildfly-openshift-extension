package org.wildfly.cloud.ejb.conformance.incluster.stateful;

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
import org.wildfly.cloud.ejb.conformance.incluster.bean.SessionSyncBeanRemote;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SessionSyncBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Tests SessionSynchronization callback delivery on a single-replica SFSB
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

    @Deployment(name = "sessionsync")
    public static WildFlyServerDescriptor service() {
        // Own deployment (archive "sessionsync.jar" → CR/pods/proxy "sessionsync"), deliberately NOT
        // the shared "service" deployment. This test needs replicas=1: @SessionSynchronization callback
        // semantics are exercised on a single, non-clustered SFSB. A clustered SFSB (the ejb-dist-cache
        // layer added at replicas>1) puts the bean behind an Infinispan cache with pessimistic locking
        // on the bean key, and the test's rapid same-session callback-flag reads then deadlock
        // (ISPN000299 lock-acquisition timeout). But keeping replicas=1 under the shared "service" name
        // provisions a different server image (no dist-cache) than the 44 replicas=2 "service" tests,
        // which forced a mid-run teardown/recreate of "service" — recreating its strict-routing proxy
        // pod and poisoning the long-lived test-executor's HTTP connection pool, cascading
        // connection-timeout failures across the suite. A distinct deployment name avoids both traps.
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "sessionsync.jar");
        jar.addClasses(SessionSyncBeanRemote.class, SessionSyncBean.class, Result.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(1)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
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

        utx.begin();
        boolean committed = false;
        try {
            bean.doWork();
            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }

        // Callback flags are read only AFTER the TX completes. The getters are
        // NOT_SUPPORTED, so calling one suspends the caller's TX; while that TX is
        // still active the SessionSynchronization interceptor holds the SFSB
        // instance lock for its whole lifetime, so a suspended-TX invocation would
        // block on that lock and time out (WFLYEJB0228). This is EJB container
        // semantics (not proxy/HTTP related). afterBegin fired during the TX and
        // its flag persists (afterCompletion never clears it), so asserting it
        // here still proves the callback was delivered.
        assertTrue("afterBegin() must be called when TX begins on the SFSB",
                bean.wasAfterBeginCalled().getValue());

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

        utx.begin();
        try {
            bean.doWork();
        } finally {
            utx.rollback();
        }

        // afterBegin fired during the TX (flag persists); read it after rollback so
        // the NOT_SUPPORTED getter doesn't self-lock against the still-active TX
        // (see testCallbacksOnCommit for the full explanation).
        assertTrue("afterBegin() must be called when TX begins on the SFSB",
                bean.wasAfterBeginCalled().getValue());

        // beforeCompletion must NOT have been called on rollback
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
