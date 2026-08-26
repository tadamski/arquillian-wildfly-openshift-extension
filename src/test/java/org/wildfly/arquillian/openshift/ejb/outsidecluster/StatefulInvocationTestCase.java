package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertEquals;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests basic SFSB invocation through the OpenShift Route.
 * Calls increment() 20 times and verifies the counter is sequential (1..20),
 * confirming session state is maintained across calls through the route.
 */
@RunWith(Arquillian.class)
public class StatefulInvocationTestCase extends OutsideClusterEjbAbstractTestCase {

    @Test
    public void testStatefulInvocation() throws Exception {
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        try {
            for (int i = 1; i <= 20; i++) {
                Result<Integer> result = sfsb.increment();
                assertEquals("Counter mismatch at call " + i, i, result.getValue().intValue());
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }
}
