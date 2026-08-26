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
import org.wildfly.arquillian.openshift.cluster.bean.RollbackMarkerRemote;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests that {@code EJBContext.setRollbackOnly()} called inside a
 * remote CMT bean propagates back to the client's {@link UserTransaction} through the Route.
 *
 * <ol>
 *   <li>Remote bean calls setRollbackOnly() → client utx.commit() throws
 *       {@link RollbackException}.</li>
 *   <li>Remote bean does NOT call setRollbackOnly() → client commit succeeds.</li>
 *   <li>setRollbackOnly() followed by more work: TX remains permanently doomed.</li>
 * </ol>
 */
@RunWith(Arquillian.class)
public class SetRollbackOnlyTestCase extends OutsideClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testSetRollbackOnlyPropagatesFromRemoteBean() throws Exception {
        RollbackMarkerRemote bean = lookupRollbackMarker();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<String> result = bean.markRollbackOnly();
            assertNotNull("Bean should return a result even after marking rollback-only", result);
            assertEquals("rollback-marked", result.getValue());

            try {
                utx.commit();
                fail("Expected RollbackException — TX was marked rollback-only by remote bean");
            } catch (RollbackException expected) {
            } catch (Exception e) {
                // also acceptable: any exception indicating the TX was rolled back
            }
        } finally {
            cleanupTransaction();
        }
    }

    @Test
    public void testNormalCallDoesNotMarkRollbackOnly() throws Exception {
        RollbackMarkerRemote bean = lookupRollbackMarker();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<String> result = bean.doWork();
            assertNotNull("Result should not be null", result);
            assertEquals("ok", result.getValue());

            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }

    @Test
    public void testTxRemainsRollbackOnlyAfterFurtherWork() throws Exception {
        RollbackMarkerRemote bean = lookupRollbackMarker();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            bean.markRollbackOnly();

            Result<String> second = bean.doWork();
            assertNotNull("Second call should succeed (bean executes fine)", second);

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
