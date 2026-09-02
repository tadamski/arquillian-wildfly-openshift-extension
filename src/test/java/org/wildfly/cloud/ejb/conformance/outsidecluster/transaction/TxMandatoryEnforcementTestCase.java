package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounter;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounterBean;

/**
 * Outside-cluster: tests {@code @TransactionAttribute(MANDATORY)} enforcement
 * through the Route.  Calling a MANDATORY bean without a TX must throw
 * {@link EJBException}; calling it within a TX must succeed.
 */
@RunWith(Arquillian.class)
public class TxMandatoryEnforcementTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(MandatoryCounter.class, MandatoryCounterBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testMandatoryWithoutTxFails() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        try {
            bean.increment();
            fail("Expected EJBException when calling MANDATORY bean outside TX");
        } catch (EJBException expected) {
        }
    }

    @Test
    public void testMandatoryWithTxSucceeds() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Integer> result = bean.increment();
            assertNotNull("Result should not be null", result);
        } finally {
            utx.rollback();
        }
    }

    @Test
    public void testMandatoryTxRollbackCycleThenNoTxFails() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        Result<Integer> r1 = bean.increment();
        assertNotNull(r1);
        utx.rollback();

        utx.begin();
        Result<Integer> r2 = bean.increment();
        assertNotNull(r2);
        utx.rollback();

        try {
            bean.increment();
            fail("Expected EJBException when calling MANDATORY bean without TX");
        } catch (EJBException expected) {
        }
    }
}
