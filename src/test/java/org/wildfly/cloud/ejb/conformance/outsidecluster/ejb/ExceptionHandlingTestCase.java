package org.wildfly.cloud.ejb.conformance.outsidecluster.ejb;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ExceptionThrower;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TestAppException;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ExceptionBean;

/**
 * Outside-cluster: tests EJB exception handling through the Route.
 * System exceptions (RuntimeException) must be wrapped in {@link EJBException};
 * application exceptions ({@code @ApplicationException}) propagate unwrapped.
 */
@RunWith(Arquillian.class)
public class ExceptionHandlingTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(ExceptionThrower.class, ExceptionBean.class, TestAppException.class);
        return serviceDescriptor(jar);
    }

    @Test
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
