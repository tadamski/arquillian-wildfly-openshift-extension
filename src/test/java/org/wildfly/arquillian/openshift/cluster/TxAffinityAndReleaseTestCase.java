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
 * Tests TX-scoped SLSB affinity and its release. Within a UserTransaction, all
 * 20 SLSB calls must route to the same pod. After commit, the next 20 calls
 * must distribute across pods — confirming TX affinity is released on commit.
 */
@RunWith(Arquillian.class)
public class TxAffinityAndReleaseTestCase extends InClusterEjbAbstractTestCase {

    @Test
    @OperateOnDeployment("client")
    public void testTxAffinityAndRelease() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            List<String> txNodes = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                Result<Integer> result = slsb.increment();
                txNodes.add(result.getNode());
            }
            utx.commit();
            committed = true;

            Set<String> uniqueTxNodes = new HashSet<>(txNodes);
            assertEquals("Within TX, all SLSB calls must go to same pod", 1, uniqueTxNodes.size());
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }

        List<String> postTxNodes = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Result<Integer> result = slsb.increment();
            postTxNodes.add(result.getNode());
        }

        Set<String> uniquePostTxNodes = new HashSet<>(postTxNodes);
        assertTrue("After TX commit, SLSB calls should distribute", uniquePostTxNodes.size() >= 2);
    }
}
