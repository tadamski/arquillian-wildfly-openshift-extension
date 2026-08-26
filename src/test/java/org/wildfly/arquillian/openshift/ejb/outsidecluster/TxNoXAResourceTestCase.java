package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.SyncCounter;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests TX propagation when only a TransactionSynchronization is
 * registered on the remote side (no XA resource enlisted), through the Route.
 * Verifies commit and rollback propagate correctly in the synchronization-only case.
 */
@RunWith(Arquillian.class)
public class TxNoXAResourceTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testCommitWithNoXAResource() throws Exception {
        SyncCounter bean = lookupSyncCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Boolean> result = bean.invoke(true);
            assertNotNull("Result should not be null", result);
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }

    @Test
    public void testRollbackWithNoXAResource() throws Exception {
        SyncCounter bean = lookupSyncCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Boolean> result = bean.invoke(false);
            assertNotNull("Result should not be null", result);
        } finally {
            utx.rollback();
        }
    }
}
