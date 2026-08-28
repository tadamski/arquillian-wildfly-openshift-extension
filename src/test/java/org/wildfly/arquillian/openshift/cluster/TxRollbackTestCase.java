package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests basic client-side UserTransaction rollback over EJB-over-HTTP. Begins a TX,
 * invokes a SLSB, and rolls back. Expects the rollback to complete cleanly.
 */
@RunWith(Arquillian.class)
public class TxRollbackTestCase extends InClusterEjbAbstractTestCase {

    @Test
    @OperateOnDeployment("client")
    public void testTxRollback() throws Exception {
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Integer> result = slsb.increment();
            assertNotNull("EJB call within TX must return a result", result);
            assertTrue("Increment value must be positive, got: " + result.getValue(),
                    result.getValue() > 0);
            assertNotNull("Result must carry the server node identity", result.getNode());
        } finally {
            utx.rollback();
        }
    }
}
