package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.UUID;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Outside-cluster: tests basic client-side {@link UserTransaction} commit
 * through the OpenShift Route.  Begins a TX, invokes a SLSB, and commits.
 * Verifies server-side TX outcome via a singleton TransactionChecker.
 */
@RunWith(Arquillian.class)
public class TxCommitTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(TransactionCheckerRemote.class, TransactionCheckerBean.class,
                Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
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
            assertNotNull(result);
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                cleanupTransaction();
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
