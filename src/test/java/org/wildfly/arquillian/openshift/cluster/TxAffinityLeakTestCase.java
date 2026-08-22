package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests that TX affinity does not leak after commit. Verifies SLSB calls are
 * pinned to one pod during a TX, then distribute again after the TX ends. This
 * catches bugs where stale TX affinity persists beyond the transaction boundary.
 */
@RunWith(Arquillian.class)
public class TxAffinityLeakTestCase extends InClusterEjbAbstractTestCase {

    @Test
    @OperateOnDeployment("client")
    public void testTxAffinityDoesNotLeak() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        List<String> txNodes = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                Result<Integer> result = slsb.increment();
                txNodes.add(result.getNode());
            }
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }

        Set<String> uniqueTxNodes = new HashSet<>(txNodes);
        assertEquals("TX affinity: all SLSB calls must go to one pod", 1, uniqueTxNodes.size());

        List<String> postNodes = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Result<Integer> result = slsb.increment();
            postNodes.add(result.getNode());
        }

        Set<String> uniquePostNodes = new HashSet<>(postNodes);
        assertTrue("After TX commit, SLSB calls must distribute again", uniquePostNodes.size() >= 2);
    }
}
