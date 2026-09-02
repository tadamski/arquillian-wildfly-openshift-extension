package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ExceptionThrower;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TestAppException;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ExceptionBean;

/**
 * Tests EJB exception handling over HTTP transport. Verifies that system exceptions
 * (RuntimeException) are wrapped in EJBException per spec, while application
 * exceptions (@ApplicationException) propagate unwrapped to the client.
 */
@RunWith(Arquillian.class)
public class ExceptionHandlingTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(ExceptionThrower.class, ExceptionBean.class, TestAppException.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testSystemExceptionWrappedInEjbException() throws Exception {
        ExceptionThrower bean = lookupExceptionBean();
        try {
            bean.throwSystemException();
            fail("Expected EJBException from system exception");
        } catch (EJBException e) {
            assertNotNull("EJBException should have a message or cause", e.getMessage());
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testApplicationExceptionNotWrapped() throws Exception {
        ExceptionThrower bean = lookupExceptionBean();
        try {
            bean.throwApplicationException();
            fail("Expected TestAppException");
        } catch (TestAppException e) {
            assertNotNull("Application exception message should not be null", e.getMessage());
            assertTrue("Exception should originate from server",
                    e.getMessage().contains("app from"));
        }
    }
}
