package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.ejb.NoSuchEJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * EJB §4.2.2: "A session object's conversational state is not transactional."
 *
 * Verifies that SFSB state changes are NOT rolled back when the TX rolls back.
 * The conversational state (counter) must retain its incremented value.
 *
 * WildFly may also discard the SFSB instance entirely after rollback (§4.6.4),
 * which means NoSuchEJBException on the next call. Both behaviors are valid —
 * the key point is that state is never "rolled back" to its pre-TX value.
 */
@RunWith(Arquillian.class)
public class SfsbStateAfterRollbackTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testSfsbStateNotRolledBack() throws Exception {
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        UserTransaction utx = lookupUserTransaction();

        // Pre-TX: increment to establish baseline state
        Result<Integer> baseline = sfsb.increment();
        assertNotNull(baseline);
        int baselineValue = baseline.getValue();
        assertTrue("Baseline must be positive", baselineValue > 0);

        // In TX: increment again, then rollback
        utx.begin();
        try {
            Result<Integer> inTx = sfsb.increment();
            assertNotNull(inTx);
            assertTrue("In-TX increment must advance the counter",
                    inTx.getValue() > baselineValue);
        } finally {
            utx.rollback();
        }

        // Post-rollback: verify state was NOT rolled back
        try {
            Result<Integer> afterRollback = sfsb.increment();
            assertNotNull(afterRollback);
            // State must NOT have reverted to baselineValue — the counter should
            // continue from where the in-TX call left it (§4.2.2)
            assertTrue("Counter must not have been rolled back (§4.2.2)",
                    afterRollback.getValue() > baselineValue);
        } catch (NoSuchEJBException e) {
            // WildFly discards the SFSB instance after TX rollback (§4.6.4) —
            // also valid; the instance is gone, not "rolled back"
        }
    }
}
