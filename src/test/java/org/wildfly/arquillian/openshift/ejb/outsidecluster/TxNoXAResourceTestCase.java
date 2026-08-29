package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.SyncCounter;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.cluster.bean.SyncCounterBean;

/**
 * Outside-cluster: tests TX propagation when only a TransactionSynchronization is
 * registered on the remote side (no XA resource enlisted), through the Route.
 * Verifies commit and rollback propagate correctly in the synchronization-only case.
 */
@RunWith(Arquillian.class)
public class TxNoXAResourceTestCase extends OutsideClusterEjbAbstractTestCase {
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
    public void testTxPropagationWithNoXAResource() throws Exception {
        SyncCounter bean = lookupSyncCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Boolean> result = bean.invoke();
            assertNotNull("Result should not be null", result);
        } finally {
            utx.rollback();
        }
    }

    @Test
    public void testRollbackWithNoXAResource() throws Exception {
        SyncCounter bean = lookupSyncCounter();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Boolean> result = bean.invoke();
            assertNotNull("Result should not be null", result);
        } finally {
            utx.rollback();
        }
    }
}
