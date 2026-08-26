package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import jakarta.transaction.Status;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.BmtRemote;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests Bean-Managed Transaction (BMT) lifecycle through the Route.
 * Verifies begin/commit and begin/rollback produce correct outcomes and that the TX
 * status returns to NO_TRANSACTION after both operations complete.
 */
@RunWith(Arquillian.class)
public class BeanManagedTransactionTestCase extends OutsideClusterEjbAbstractTestCase {

    @Test
    public void testBeginAndCommit() throws Exception {
        BmtRemote bean = lookupBmtBean();
        Result<String> result = bean.beginAndCommit();
        assertNotNull("Result should not be null", result);
        assertEquals("COMMITTED", result.getValue());
    }

    @Test
    public void testBeginAndRollback() throws Exception {
        BmtRemote bean = lookupBmtBean();
        Result<String> result = bean.beginAndRollback();
        assertNotNull("Result should not be null", result);
        assertEquals("ROLLEDBACK", result.getValue());
    }

    @Test
    public void testCleanStateAfterOperations() throws Exception {
        BmtRemote bean = lookupBmtBean();
        bean.beginAndCommit();
        bean.beginAndRollback();
        Result<Integer> status = bean.getTransactionStatus();
        assertNotNull(status);
        assertEquals("TX status should be NO_TRANSACTION after BMT operations",
                Integer.valueOf(Status.STATUS_NO_TRANSACTION), status.getValue());
    }
}
