package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.NoSuchEJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TimeoutStatefulRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TimeoutStatefulBean;

/**
 * EJB §4.3.11 + §4.6 lifecycle: "@StatefulTimeout does not apply while the
 * session bean is in a method invocation or during a transaction."
 *
 * TimeoutStatefulBean has @StatefulTimeout(5, SECONDS). Without a TX, the bean
 * is removed after 5s of idle time (tested by StatefulTimeoutTestCase).
 *
 * This test verifies the TX suspension: while a TX is active and the SFSB is
 * enlisted, the idle timeout must NOT fire — even if > 5s elapse between calls.
 * After the TX commits, the timeout resumes normally.
 */
@RunWith(Arquillian.class)
public class StatefulTimeoutDuringTxTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(TimeoutStatefulRemote.class, TimeoutStatefulBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testTimeoutSuspendedDuringActiveTx() throws Exception {
        TimeoutStatefulRemote bean = lookupTimeoutStatefulBean();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> r1 = bean.invoke();
            assertNotNull(r1);
            assertEquals(Integer.valueOf(1), r1.getValue());

            // Sleep longer than the 5s @StatefulTimeout
            Thread.sleep(8_000);

            // Bean must still be alive — timeout is suspended during active TX
            Result<Integer> r2 = bean.invoke();
            assertNotNull(r2);
            assertEquals("SFSB must survive past @StatefulTimeout during active TX",
                    Integer.valueOf(2), r2.getValue());

            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }

        // After TX commit, the timeout resumes. Sleep past it.
        Thread.sleep(8_000);

        try {
            bean.invoke();
            fail("Expected NoSuchEJBException — timeout should fire after TX commit");
        } catch (NoSuchEJBException expected) {
            // Correct: timeout removed the idle bean after TX completed
        }
    }
}
