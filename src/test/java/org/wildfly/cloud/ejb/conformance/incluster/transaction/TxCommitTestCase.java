package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.UUID;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests basic client-side UserTransaction commit over EJB-over-HTTP. Begins a TX,
 * invokes a SLSB, and commits. Expects the operation to complete without errors.
 * Verifies server-side TX outcome via a singleton TransactionChecker.
 */
@RunWith(Arquillian.class)
public class TxCommitTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class, TransactionCheckerRemote.class, TransactionCheckerBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testTxCommit() throws Exception {
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        TransactionCheckerRemote checker = lookupTransactionChecker();
        UserTransaction utx = lookupUserTransaction();

        String txKey = UUID.randomUUID().toString();
        utx.begin();
        boolean committed = false;
        try {
            checker.registerForCurrentTx(txKey);
            Result<Integer> result = slsb.increment();
            assertNotNull("EJB call within TX must return a result", result);
            assertTrue("Increment value must be positive, got: " + result.getValue(),
                    result.getValue() > 0);
            assertNotNull("Result must carry the server node identity", result.getNode());
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
        assertTrue("TX commit must succeed", committed);

        int[] outcome = new int[3];
        for (int i = 0; i < 20; i++) {
            outcome = checker.getOutcome(txKey);
            if (outcome[1] > 0) break;
        }
        assertTrue("Server must see beforeCompletion", outcome[0] >= 1);
        assertTrue("Server must see afterCompletion(COMMITTED)", outcome[1] >= 1);
        assertTrue("Server must not see rollback", outcome[2] == 0);
    }
}
