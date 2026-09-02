package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SyncCounter;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SyncCounterBean;

/**
 * Tests TX propagation when only a TransactionSynchronization is registered on the
 * remote side, with no XA resource enlisted. Verifies that commit and rollback
 * still propagate correctly over EJB-over-HTTP in this synchronization-only scenario.
 */
@RunWith(Arquillian.class)
public class TxNoXAResourceTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(SyncCounter.class, SyncCounterBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testCommitWithNoXAResource() throws Exception {
        SyncCounter bean = lookupSyncCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Boolean> result = bean.invoke();
            assertNotNull("Result should not be null", result);
            assertNotNull("Node should not be null", result.getNode());
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testRollbackWithNoXAResource() throws Exception {
        SyncCounter bean = lookupSyncCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Boolean> result = bean.invoke();
            assertNotNull("Result should not be null", result);
            assertNotNull("Node should not be null", result.getNode());
        } finally {
            utx.rollback();
        }
    }
}
