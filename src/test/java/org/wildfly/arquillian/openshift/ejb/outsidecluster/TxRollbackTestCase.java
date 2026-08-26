package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests basic client-side {@link UserTransaction} rollback
 * through the OpenShift Route.  Begins a TX, invokes a SLSB, and rolls back.
 */
@RunWith(Arquillian.class)
public class TxRollbackTestCase extends OutsideClusterEjbAbstractTestCase {

    @Test
    public void testTxRollback() throws Exception {
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Integer> result = slsb.increment();
            assertNotNull(result);
        } finally {
            utx.rollback();
        }
    }
}
