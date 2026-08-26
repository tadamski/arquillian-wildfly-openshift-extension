package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.SessionSyncBeanRemote;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests SessionSynchronization callback delivery on a SFSB
 * through the Route (EJB §4.3.6).
 *
 * <p>Callbacks fire on the pod that owns the SFSB instance; the TX coordinator
 * is on the same node.  From outside the cluster the behaviour is identical —
 * the assertions cover the spec contract, not pod names.</p>
 *
 * <ol>
 *   <li>Commit path: afterBegin + beforeCompletion + afterCompletion(COMMITTED).</li>
 *   <li>Rollback path: afterBegin + afterCompletion(ROLLEDBACK), no beforeCompletion.</li>
 *   <li>Multiple TX cycles: callbacks reset correctly between transactions.</li>
 * </ol>
 */
@RunWith(Arquillian.class)
public class SessionSynchronizationTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testCallbacksOnCommit() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        UserTransaction utx = lookupUserTransaction();

        bean.reset();

        utx.begin();
        boolean committed = false;
        try {
            bean.doWork();

            assertTrue("afterBegin() must be called when TX begins on the SFSB",
                    bean.wasAfterBeginCalled().getValue());

            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }

        assertTrue("beforeCompletion() must be called before TX commit",
                bean.wasBeforeCompletionCalled().getValue());

        int status = bean.getAfterCompletionStatus().getValue();
        assertEquals("afterCompletion() must be called with STATUS_COMMITTED after commit",
                Status.STATUS_COMMITTED, status);
    }

    @Test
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

        assertTrue("beforeCompletion() must NOT be called on rollback",
                !bean.wasBeforeCompletionCalled().getValue());

        int status = bean.getAfterCompletionStatus().getValue();
        assertEquals("afterCompletion() must be called with STATUS_ROLLEDBACK after rollback",
                Status.STATUS_ROLLEDBACK, status);
    }

    @Test
    public void testCallbacksResetBetweenTransactions() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        UserTransaction utx = lookupUserTransaction();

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
