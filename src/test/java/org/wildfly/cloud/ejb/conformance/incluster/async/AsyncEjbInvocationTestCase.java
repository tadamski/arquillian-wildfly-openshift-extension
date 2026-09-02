package org.wildfly.cloud.ejb.conformance.incluster.async;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AsyncEchoRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AsyncEchoBean;

/**
 * Tests @Asynchronous EJB invocation over HTTP. Verifies that a single async call
 * returns the correct result via Future.get(), and that multiple concurrent async
 * calls each complete independently with correct values.
 */
@RunWith(Arquillian.class)
public class AsyncEjbInvocationTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(AsyncEchoRemote.class, AsyncEchoBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testAsyncReturnsCorrectResult() throws Exception {
        AsyncEchoRemote bean = lookupAsyncEcho();
        Future<Result<String>> future = bean.echo("hello");
        Result<String> result = future.get(30, TimeUnit.SECONDS);
        assertNotNull("Result should not be null", result);
        assertEquals("hello", result.getValue());
        assertNotNull("Node should not be null", result.getNode());
    }

    @Test
    @OperateOnDeployment("client")
    public void testMultipleAsyncCalls() throws Exception {
        AsyncEchoRemote bean = lookupAsyncEcho();
        List<Future<Result<String>>> futures = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            futures.add(bean.echo("msg-" + i));
        }
        for (int i = 0; i < 3; i++) {
            Result<String> result = futures.get(i).get(30, TimeUnit.SECONDS);
            assertNotNull("Result " + i + " should not be null", result);
            assertEquals("msg-" + i, result.getValue());
            assertNotNull("Node should not be null for result " + i, result.getNode());
        }
    }
}
