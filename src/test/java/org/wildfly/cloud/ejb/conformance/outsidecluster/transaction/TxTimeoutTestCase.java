package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.SlowStatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Outside-cluster: tests {@link UserTransaction} timeout through the Route.
 * Sets a 2-second TX timeout and invokes a slow bean (5 s sleep) — expects
 * the bean invocation itself to fail due to the timeout.
 *
 * <p>The commit path is not tested because outside-cluster commit is blocked
 * by WFTXN0031 regardless of timeout.  The timeout is verified by the exception
 * thrown during the slow bean invocation.</p>
 */
@RunWith(Arquillian.class)
public class TxTimeoutTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class,
                SlowStatefulIncrementorBean.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testTransactionTimeout() throws Exception {
        Incrementor slowBean = lookupIncrementor("SlowStatefulIncrementorBean", true);
        UserTransaction utx = lookupUserTransaction();

        boolean exceptionThrown = false;
        utx.setTransactionTimeout(2);
        utx.begin();
        try {
            slowBean.increment();
        } catch (Exception e) {
            exceptionThrown = true;
        } finally {
            cleanupTransaction();
        }
        assertTrue("Expected TX timeout to cause exception during slow bean invocation", exceptionThrown);
    }

    @Test
    public void testNormalTxSucceedsWithDefaultTimeout() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Integer> result = bean.increment();
            assertNotNull(result);
        } finally {
            utx.rollback();
        }
    }
}
