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
 * Tests affinity behavior when SFSB and SLSB are used together with transactions.
 * Within a TX, SLSB calls must all route to one pod (TX affinity). After TX commit,
 * SLSB calls must distribute across pods again, while the SFSB remains pinned to
 * its original node (session affinity survives TX lifecycle).
 */
@RunWith(Arquillian.class)
public class MixedBeanAffinityTestCase extends InClusterEjbAbstractTestCase {

    @Test
    @OperateOnDeployment("client")
    public void testMixedBeanAffinity() throws Exception {
        cleanupTransaction();
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        try {
            Result<Integer> sfsbResult = sfsb.increment();
            String sfsbTarget = sfsbResult.getNode();

            utx.begin();
            boolean committed = false;
            try {
                List<String> slsbTxNodes = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    Result<Integer> slsbResult = slsb.increment();
                    slsbTxNodes.add(slsbResult.getNode());
                }

                Set<String> uniqueSlsbTxNodes = new HashSet<>(slsbTxNodes);
                assertEquals("SLSB calls within TX must all go to one pod",
                        1, uniqueSlsbTxNodes.size());

                utx.commit();
                committed = true;
            } finally {
                if (!committed) {
                    try { utx.rollback(); } catch (Exception ignored) {}
                }
            }

            List<String> slsbPostNodes = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                Result<Integer> slsbResult = slsb.increment();
                slsbPostNodes.add(slsbResult.getNode());
            }

            Set<String> uniqueSlsbPostNodes = new HashSet<>(slsbPostNodes);
            assertTrue("SLSB must distribute after TX commit", uniqueSlsbPostNodes.size() >= 2);

            sfsbResult = sfsb.increment();
            assertEquals("SFSB must stay pinned after TX commit", sfsbTarget, sfsbResult.getNode());
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }
}
