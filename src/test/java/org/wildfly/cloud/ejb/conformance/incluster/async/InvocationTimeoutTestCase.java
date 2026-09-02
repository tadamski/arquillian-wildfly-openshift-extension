package org.wildfly.cloud.ejb.conformance.incluster.async;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.TimeUnit;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.ejb.client.EJBClient;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.SlowStatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests EJBClient.setInvocationTimeout() over HTTP. Sets a 2-second timeout on a
 * slow bean that sleeps 5 seconds — expects a timeout exception. Also verifies
 * that a normal (fast) invocation succeeds without timeout issues.
 */
@RunWith(Arquillian.class)
public class InvocationTimeoutTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, SlowStatefulIncrementorBean.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testInvocationTimeout() throws Exception {
        Incrementor slowBean = lookupIncrementor("SlowStatefulIncrementorBean", true);
        EJBClient.setInvocationTimeout(slowBean, 2, TimeUnit.SECONDS);

        boolean exceptionThrown = false;
        try {
            slowBean.increment();
        } catch (Exception e) {
            exceptionThrown = true;
        }
        assertTrue("Invocation should have timed out", exceptionThrown);
    }

    @Test
    @OperateOnDeployment("client")
    public void testNormalInvocationSucceeds() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        Result<Integer> result = bean.increment();
        assertNotNull("Result should not be null", result);
        assertNotNull("Value should not be null", result.getValue());
        assertNotNull("Node should not be null", result.getNode());
    }
}
