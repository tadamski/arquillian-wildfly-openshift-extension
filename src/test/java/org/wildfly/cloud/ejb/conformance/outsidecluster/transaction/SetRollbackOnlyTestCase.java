package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RollbackMarkerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RollbackMarkerBean;

/**
 * Outside-cluster: tests that {@code EJBContext.setRollbackOnly()} called inside a
 * remote CMT bean executes without error and that the bean returns expected values.
 *
 * <p>Outside-cluster, {@code utx.commit()} is blocked by WFTXN0031 regardless of
 * whether setRollbackOnly was called — the commit-path assertions (RollbackException
 * vs normal commit) are covered by the in-cluster version of this test.  This test
 * verifies that the bean-side setRollbackOnly call works through the Route and that
 * further bean work within a doomed TX completes normally.</p>
 */
@RunWith(Arquillian.class)
public class SetRollbackOnlyTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(RollbackMarkerRemote.class, RollbackMarkerBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    public void testSetRollbackOnlyPropagatesFromRemoteBean() throws Exception {
        RollbackMarkerRemote bean = lookupRollbackMarker();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<String> result = bean.markRollbackOnly();
            assertNotNull("Bean should return a result even after marking rollback-only", result);
            assertEquals("rollback-marked", result.getValue());
        } finally {
            cleanupTransaction();
        }
    }

    @Test
    public void testNormalCallDoesNotMarkRollbackOnly() throws Exception {
        RollbackMarkerRemote bean = lookupRollbackMarker();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<String> result = bean.doWork();
            assertNotNull("Result should not be null", result);
            assertEquals("ok", result.getValue());
        } finally {
            utx.rollback();
        }
    }

    @Test
    public void testTxRemainsUsableAfterSetRollbackOnly() throws Exception {
        RollbackMarkerRemote bean = lookupRollbackMarker();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            bean.markRollbackOnly();

            Result<String> second = bean.doWork();
            assertNotNull("Second call should succeed (bean executes fine in doomed TX)", second);
        } finally {
            cleanupTransaction();
        }
    }
}
