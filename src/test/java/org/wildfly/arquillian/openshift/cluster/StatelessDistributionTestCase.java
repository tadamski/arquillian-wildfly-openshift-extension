package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests SLSB load distribution across pods. Makes 20 SLSB calls and verifies
 * they are distributed across at least 2 different pods (no sticky affinity
 * outside a TX context).
 */
@RunWith(Arquillian.class)
public class StatelessDistributionTestCase extends InClusterEjbAbstractTestCase {

    @Test
    @OperateOnDeployment("client")
    public void testStatelessInvocation() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);

        Set<String> nodes = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            Result<Integer> result = slsb.increment();
            assertNotNull("Result should not be null", result);
            nodes.add(result.getNode());
        }
        assertTrue("SLSB calls should distribute across pods", nodes.size() >= 2);
    }
}
