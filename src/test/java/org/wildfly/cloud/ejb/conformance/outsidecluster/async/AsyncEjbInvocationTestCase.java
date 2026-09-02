package org.wildfly.cloud.ejb.conformance.outsidecluster.async;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AsyncEchoRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AsyncEchoBean;

/**
 * Outside-cluster: tests {@code @Asynchronous} EJB invocation through the Route.
 * Verifies that a single async call returns the correct result via {@code Future.get()},
 * and that multiple concurrent async calls each complete with correct values.
 *
 * <p>The in-cluster version additionally checks that calls distribute across pods;
 * that assertion is omitted — pod names are not observable from outside.</p>
 */
@RunWith(Arquillian.class)
public class AsyncEjbInvocationTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(AsyncEchoRemote.class, AsyncEchoBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    public void testAsyncReturnsCorrectResult() throws Exception {
        AsyncEchoRemote bean = lookupAsyncEcho();
        Future<Result<String>> future = bean.echo("hello");
        Result<String> result = future.get(30, TimeUnit.SECONDS);
        assertNotNull("Result should not be null", result);
        assertEquals("hello", result.getValue());
    }

    @Test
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
        }
    }
}
