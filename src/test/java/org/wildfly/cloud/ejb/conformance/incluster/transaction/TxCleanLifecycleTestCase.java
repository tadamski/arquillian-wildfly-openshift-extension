package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounter;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounterBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests clean TX lifecycle over HTTP. Verifies that commit→rollback→commit cycles
 * leave no stale TX state, and that a MANDATORY bean can be called successfully
 * across multiple TX cycles with alternating commit/rollback outcomes.
 */
@RunWith(Arquillian.class)
public class TxCleanLifecycleTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class, MandatoryCounter.class, MandatoryCounterBean.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testCommitRollbackCommitCycle() throws Exception {
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        Result<Integer> r1 = slsb.increment();
        assertNotNull(r1);
        utx.commit();

        utx.begin();
        Result<Integer> r2 = slsb.increment();
        assertNotNull(r2);
        utx.rollback();

        utx.begin();
        Result<Integer> r3 = slsb.increment();
        assertNotNull("Third TX after rollback should succeed (no stale state)", r3);
        utx.commit();
    }

    @Test
    @OperateOnDeployment("client")
    public void testMandatoryBeanMultipleTxCycles() throws Exception {
        MandatoryCounter bean = lookupMandatoryCounter();
        UserTransaction utx = lookupUserTransaction();

        for (int i = 0; i < 3; i++) {
            utx.begin();
            Result<Integer> result = bean.increment();
            assertNotNull("Cycle " + i + " should succeed inside TX", result);
            if (i % 2 == 0) {
                utx.commit();
            } else {
                utx.rollback();
            }
        }
    }
}
