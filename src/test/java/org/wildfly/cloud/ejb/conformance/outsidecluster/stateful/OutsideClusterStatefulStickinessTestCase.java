package org.wildfly.cloud.ejb.conformance.outsidecluster.stateful;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Outside-cluster: tests SFSB session stickiness through the OpenShift Route.
 *
 * <p>The in-cluster version ({@code StatefulStickinessTestCase}) asserts that all
 * 100 calls land on the <em>same named pod</em> — something only visible from
 * inside the cluster.  This test instead validates the observable effect: the
 * SFSB counter is strictly monotonic across 50 calls, which is only possible if
 * every call reaches the same bean instance.  Route/HAProxy cookie-based affinity
 * is what preserves that stickiness from outside.</p>
 */
@RunWith(Arquillian.class)
public class OutsideClusterStatefulStickinessTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    private static final int CALL_COUNT = 50;

    /**
     * Counter must increment from 1 to {@value #CALL_COUNT} without any gap —
     * confirming every call hits the same bean instance through the route.
     */
    @Test
    public void testStatefulCounterIsMonotonicThroughRoute() throws Exception {
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        try {
            for (int i = 1; i <= CALL_COUNT; i++) {
                Result<Integer> result = sfsb.increment();
                assertNotNull("Call " + i + " must return a non-null result", result);
                assertEquals("Counter must be sequential at call " + i,
                        i, result.getValue().intValue());
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }

    /**
     * Two independent SFSB proxies maintain separate counters through the route —
     * confirms independent session cookies are managed correctly.
     */
    @Test
    public void testTwoIndependentSessionsThroughRoute() throws Exception {
        Incrementor sessionA = lookupIncrementor("StatefulIncrementorBean", true);
        Incrementor sessionB = lookupIncrementor("StatefulIncrementorBean", true);
        try {
            for (int i = 1; i <= 5; i++) {
                Result<Integer> a = sessionA.increment();
                Result<Integer> b = sessionB.increment();
                assertNotNull(a);
                assertNotNull(b);
                assertEquals("Session A counter at call " + i, i, a.getValue().intValue());
                assertEquals("Session B counter at call " + i, i, b.getValue().intValue());
            }
        } finally {
            try { sessionA.remove(); } catch (Exception ignored) {}
            try { sessionB.remove(); } catch (Exception ignored) {}
        }
    }
}
