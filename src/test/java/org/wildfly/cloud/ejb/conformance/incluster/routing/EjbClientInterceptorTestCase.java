package org.wildfly.cloud.ejb.conformance.incluster.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ContextDataEcho;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ContextDataInterceptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ContextDataEchoBean;

/**
 * Tests client-side EJBClientInterceptor context data propagation over HTTP transport.
 * A ContextDataInterceptor attaches key/value pairs on the client side; the server-side
 * ContextDataEchoBean reads them from the invocation context and returns them.
 * Verifies single and multiple context data values propagate correctly.
 */
@RunWith(Arquillian.class)
public class EjbClientInterceptorTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(ContextDataEcho.class, ContextDataEchoBean.class, ContextDataInterceptor.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testInterceptorDataPropagation() throws Exception {
        ContextDataEcho bean = lookupContextDataEcho();
        Result<String> result = bean.echo(ContextDataInterceptor.TEST_KEY);
        assertNotNull("Result should not be null", result);
        assertEquals("Interceptor data should propagate to server",
                ContextDataInterceptor.TEST_VALUE, result.getValue());
    }

    @Test
    @OperateOnDeployment("client")
    public void testMultipleInterceptorValues() throws Exception {
        ContextDataEcho bean = lookupContextDataEcho();

        Result<String> first = bean.echo(ContextDataInterceptor.TEST_KEY);
        assertNotNull("First result should not be null", first);
        assertEquals(ContextDataInterceptor.TEST_VALUE, first.getValue());

        Result<String> second = bean.echo(ContextDataInterceptor.SECOND_KEY);
        assertNotNull("Second result should not be null", second);
        assertEquals(ContextDataInterceptor.SECOND_VALUE, second.getValue());
    }
}
