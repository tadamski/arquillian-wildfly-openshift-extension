package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.ExceptionThrower;
import org.wildfly.arquillian.openshift.cluster.bean.TestAppException;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;

/**
 * Outside-cluster: tests EJB exception handling through the Route.
 * System exceptions (RuntimeException) must be wrapped in {@link EJBException};
 * application exceptions ({@code @ApplicationException}) propagate unwrapped.
 */
@RunWith(Arquillian.class)
public class ExceptionHandlingTestCase extends OutsideClusterEjbAbstractTestCase {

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
