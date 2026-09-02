package org.wildfly.cloud.ejb.conformance.outsidecluster.ejb;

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
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Outside-cluster: confirms basic SLSB reachability through the OpenShift Route.
 *
 * <p>This is the simplest possible outside-cluster smoke test: JNDI lookup
 * resolves, the bean is invocable, and a non-null result with a positive value
 * is returned.  It does not assert pod distribution — that is an in-cluster concern.</p>
 */
@RunWith(Arquillian.class)
public class StatelessInvocationTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    public void testStatelessInvocationViaRoute() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);

        Result<Integer> result = bean.increment();

        assertNotNull("Result should not be null", result);
        assertNotNull("Value should not be null", result.getValue());
        assertEquals("First increment must return 1 (or any positive value)",
                true, result.getValue() >= 1);
    }

    @Test
    public void testMultipleStatelessInvocations() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);

        for (int i = 0; i < 5; i++) {
            Result<Integer> result = bean.increment();
            assertNotNull("Call " + i + " must return a non-null result", result);
            assertNotNull("Call " + i + " value must not be null", result.getValue());
        }
    }
}
