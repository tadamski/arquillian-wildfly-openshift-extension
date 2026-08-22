package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests UserTransaction timeout handling over HTTP. Sets a 2-second TX timeout and
 * invokes a slow bean (5s sleep) — expects a timeout/rollback exception. Also
 * verifies that a normal TX with default timeout succeeds.
 */
@RunWith(Arquillian.class)
public class TxTimeoutTestCase extends InClusterEjbAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testTransactionTimeout() throws Exception {
        Incrementor slowBean = lookupIncrementor("SlowStatefulIncrementorBean", true);
        UserTransaction utx = lookupUserTransaction();

        boolean exceptionThrown = false;
        utx.setTransactionTimeout(2);
        utx.begin();
        try {
            slowBean.increment();
            utx.commit();
        } catch (Exception e) {
            exceptionThrown = true;
        }
        assertTrue("Expected TX timeout to cause rollback or exception", exceptionThrown);
    }

    @Test
    @OperateOnDeployment("client")
    public void testNormalTxSucceedsWithDefaultTimeout() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> result = bean.increment();
            assertNotNull(result);
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
    }
}
