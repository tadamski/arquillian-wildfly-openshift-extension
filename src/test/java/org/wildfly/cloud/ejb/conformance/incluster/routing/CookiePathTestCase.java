package org.wildfly.cloud.ejb.conformance.incluster.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests HTTP invoker cookie path handling for SFSB sessions behind HAProxy.
 * Verifies that two independent SFSB proxies maintain separate sessions with
 * independent counters, and that session affinity is preserved across 10
 * consecutive calls via cookie-based routing.
 */
@RunWith(Arquillian.class)
public class CookiePathTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testIndependentSessionsViaHAProxy() throws Exception {
        Incrementor sessionA = lookupIncrementor("StatefulIncrementorBean", true);
        Incrementor sessionB = lookupIncrementor("StatefulIncrementorBean", true);

        Result<Integer> a1 = sessionA.increment();
        assertNotNull(a1);
        assertEquals("Session A first call", Integer.valueOf(1), a1.getValue());

        Result<Integer> b1 = sessionB.increment();
        assertNotNull(b1);
        assertEquals("Session B first call", Integer.valueOf(1), b1.getValue());

        Result<Integer> a2 = sessionA.increment();
        assertNotNull(a2);
        assertEquals("Session A second call should be independent", Integer.valueOf(2), a2.getValue());

        Result<Integer> b2 = sessionB.increment();
        assertNotNull(b2);
        assertEquals("Session B second call should be independent", Integer.valueOf(2), b2.getValue());
    }

    @Test
    @OperateOnDeployment("client")
    public void testSessionAffinityThroughProxy() throws Exception {
        Incrementor bean = lookupIncrementor("StatefulIncrementorBean", true);

        Result<Integer> first = bean.increment();
        assertNotNull(first);
        String node = first.getNode();
        assertNotNull("Node should not be null", node);

        for (int i = 2; i <= 10; i++) {
            Result<Integer> result = bean.increment();
            assertNotNull(result);
            assertEquals("Call " + i + " should return sequential value",
                    Integer.valueOf(i), result.getValue());
            assertEquals("All calls should hit the same node via cookie affinity",
                    node, result.getNode());
        }
    }
}
