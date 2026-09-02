package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounter;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounterBean;

/**
 * Tests @TransactionAttribute(MANDATORY) enforcement over HTTP. Calling a MANDATORY
 * bean without a TX must throw EJBException. Calling it within a TX must succeed.
 * Also tests commit/rollback cycles to verify MANDATORY enforcement is consistent.
 */
@RunWith(Arquillian.class)
public class TxMandatoryEnforcementTestCase extends InClusterEjbAbstractTestCase {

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
    @OperateOnDeployment("client")
    public void testMandatoryWithoutTxFails() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        try {
            bean.increment();
            fail("Expected EJBException when calling MANDATORY bean outside TX");
        } catch (EJBException expected) {
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testMandatoryWithTxSucceeds() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> result = bean.increment();
            assertNotNull("Result should not be null", result);
            assertNotNull("Node should not be null", result.getNode());
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testMandatoryTxCommitAndRollbackCycle() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        Result<Integer> r1 = bean.increment();
        assertNotNull(r1);
        utx.commit();

        utx.begin();
        Result<Integer> r2 = bean.increment();
        assertNotNull(r2);
        utx.rollback();

        try {
            bean.increment();
            fail("Expected EJBException after rollback when calling without TX");
        } catch (EJBException expected) {
        }
    }
}
