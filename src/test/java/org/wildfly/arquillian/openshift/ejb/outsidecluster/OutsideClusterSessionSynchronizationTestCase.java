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
 * Outside-cluster: tests SessionSynchronization callbacks when the TX coordinator
 * is driven through the OpenShift Route.
 *
 * <p>This is a dedicated outside-cluster counterpart to
 * {@link SessionSynchronizationTestCase}.  It focuses on the
 * <em>route-specific</em> concern: the 2PC callbacks (beforeCompletion /
 * afterCompletion) must travel from the coordinator on the service pod
 * back to the client through the route, confirming the Elytron authentication
 * configuration in {@code wildfly-config-remote.xml} is correct.</p>
 *
 * <p>The key observable difference from the in-cluster version: the
 * {@code UserTransaction} is a <em>remote</em> handle obtained via the route
 * URL, not a local JNDI binding.</p>
 */
@RunWith(Arquillian.class)
public class OutsideClusterSessionSynchronizationTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    /**
     * Commit path through the route: afterBegin fires, beforeCompletion fires,
     * afterCompletion is called with STATUS_COMMITTED.
     * Confirms the Elytron config authenticates the 2PC callbacks correctly.
     */
    @Test
    public void testSessionSyncCallbacksOnCommitThroughRoute() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        UserTransaction utx = lookupUserTransaction();

        bean.reset();

        utx.begin();
        boolean committed = false;
        try {
            bean.doWork();

            assertTrue("afterBegin() must fire when TX begins on the SFSB through the route",
                    bean.wasAfterBeginCalled().getValue());

            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }

        assertTrue("beforeCompletion() must fire before commit through the route",
                bean.wasBeforeCompletionCalled().getValue());
        assertEquals("afterCompletion() must report STATUS_COMMITTED through the route",
                Status.STATUS_COMMITTED,
                (int) bean.getAfterCompletionStatus().getValue());
    }

    /**
     * Rollback path through the route: afterBegin fires, beforeCompletion does NOT
     * fire (spec §4.3.6), afterCompletion is called with STATUS_ROLLEDBACK.
     */
    @Test
    public void testSessionSyncCallbacksOnRollbackThroughRoute() throws Exception {
        SessionSyncBeanRemote bean = lookupSessionSyncBean();
        UserTransaction utx = lookupUserTransaction();

        bean.reset();

        utx.begin();
        try {
            bean.doWork();

            assertTrue("afterBegin() must fire on the SFSB",
                    bean.wasAfterBeginCalled().getValue());
        } finally {
            utx.rollback();
        }

        assertTrue("beforeCompletion() must NOT fire on rollback",
                !bean.wasBeforeCompletionCalled().getValue());
        assertEquals("afterCompletion() must report STATUS_ROLLEDBACK",
                Status.STATUS_ROLLEDBACK,
                (int) bean.getAfterCompletionStatus().getValue());
    }
}
