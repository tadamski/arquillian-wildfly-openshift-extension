package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;
import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.NeverTxBeanRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.NeverTxBean;

/**
 * Outside-cluster: tests {@code @TransactionAttribute(NEVER)} enforcement through the Route.
 *
 * <ol>
 *   <li>Called without a TX → must succeed and return a result.</li>
 *   <li>Called with an active TX → must throw {@link EJBException}.</li>
 *   <li>After the failed NEVER call, the outer TX is still active (verified via status check).</li>
 * </ol>
 */
@RunWith(Arquillian.class)
public class NeverTransactionTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(NeverTxBeanRemote.class, NeverTxBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testNeverWithoutTxSucceeds() throws Exception {
        NeverTxBeanRemote bean = lookupNeverTxBean();
        Result<String> result = bean.doWork();
        assertNotNull("Result should not be null", result);
    }

    @Test
    public void testNeverWithTxThrowsEjbException() throws Exception {
        NeverTxBeanRemote bean = lookupNeverTxBean();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            bean.doWork();
            fail("Expected EJBException — NEVER bean must reject call inside a TX");
        } catch (EJBException expected) {
        } finally {
            cleanupTransaction();
        }
    }

    @Test
    public void testOuterTxSurvivesNeverRejection() throws Exception {
        NeverTxBeanRemote neverBean = lookupNeverTxBean();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            try {
                neverBean.doWork();
                fail("Expected EJBException");
            } catch (EJBException expected) {
            }

            int status = utx.getStatus();
            assertTrue("Outer TX should still be active after NEVER rejection, got status: " + status,
                    status == Status.STATUS_ACTIVE
                    || status == Status.STATUS_MARKED_ROLLBACK);
        } finally {
            cleanupTransaction();
        }
    }
}
