package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertEquals;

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
 * Tests basic SFSB invocation over HTTP with 2 replicas. Calls increment() 20 times
 * and verifies the counter is sequential (1..20) and all calls are routed to the
 * same pod (session affinity).
 */
@RunWith(Arquillian.class)
public class StatefulInvocationTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testStatefulInvocation() throws Exception {
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        try {
            String target = null;
            for (int i = 1; i <= 20; i++) {
                Result<Integer> result = sfsb.increment();
                assertEquals("Counter mismatch", i, result.getValue().intValue());
                if (target == null) {
                    target = result.getNode();
                }
                assertEquals("SFSB affinity lost on iteration " + i, target, result.getNode());
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }
}
