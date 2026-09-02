package org.wildfly.cloud.ejb.conformance.incluster.routing;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ForwardingRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ForwardingBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests server-side EJB-to-EJB forwarding over HTTP. A ForwardingBean on the server
 * calls another EJB and returns the combined result. Verifies forwarding works both
 * with and without an active UserTransaction context.
 */
@RunWith(Arquillian.class)
public class EjbForwardingTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(ForwardingRemote.class, ForwardingBean.class, Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testForwardingWithoutTx() throws Exception {
        ForwardingRemote bean = lookupForwardingBean();
        Result<String> result = bean.forward();
        assertNotNull("Result should not be null", result);
        assertNotNull("Value should not be null", result.getValue());
        assertTrue("Value should start with 'forwarded:'",
                result.getValue().startsWith("forwarded:"));
        assertNotNull("Node should not be null", result.getNode());
    }

    @Test
    @OperateOnDeployment("client")
    public void testForwardingWithinTx() throws Exception {
        UserTransaction utx = lookupUserTransaction();
        try {
            utx.begin();
            ForwardingRemote bean = lookupForwardingBean();
            Result<String> result = bean.forward();
            utx.commit();
            assertNotNull("Result should not be null", result);
            assertNotNull("Value should not be null", result.getValue());
            assertTrue("Value should start with 'forwarded:'",
                    result.getValue().startsWith("forwarded:"));
        } catch (Exception e) {
            cleanupTransaction();
            throw e;
        }
    }
}
