package org.wildfly.cloud.ejb.conformance.outsidecluster.stateful;

import static org.junit.Assert.assertEquals;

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
 * Outside-cluster: tests basic SFSB invocation through the OpenShift Route.
 * Calls increment() 20 times and verifies the counter is sequential (1..20),
 * confirming session state is maintained across calls through the route.
 */
@RunWith(Arquillian.class)
public class StatefulInvocationTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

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
