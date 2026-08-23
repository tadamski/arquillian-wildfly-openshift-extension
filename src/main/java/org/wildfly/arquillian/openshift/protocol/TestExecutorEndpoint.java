package org.wildfly.arquillian.openshift.protocol;

import java.lang.reflect.Method;

// import org.jboss.arquillian.junit.container.JUnitTestRunner;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;

@Path("/")
public class TestExecutorEndpoint {

    @GET
    @Produces("text/plain")
    public Response foo(@jakarta.ws.rs.core.Context UriInfo info) {
        String className = info.getQueryParameters().getFirst("class");
        String methodName = info.getQueryParameters().getFirst("method");
        try {
            Class<?> testClass = TestExecutorEndpoint.class.getClassLoader().loadClass(className);
            Method method = testClass.getDeclaredMethod(methodName, new Class<?>[0]);
            method.invoke(testClass.newInstance(), new Object[0]);
            return Response.ok().build();
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            java.io.StringWriter sw = new java.io.StringWriter();
            cause.printStackTrace(new java.io.PrintWriter(sw));
            return Response.status(500).entity(cause.getClass().getName()
                    + ": " + cause.getMessage() + "\n" + sw.toString()).build();
        } catch (Exception e) {
            java.io.StringWriter sw = new java.io.StringWriter();
            e.printStackTrace(new java.io.PrintWriter(sw));
            return Response.status(500).entity(e.getClass().getName()
                    + ": " + e.getMessage() + "\n" + sw.toString()).build();
        }
    }
}
