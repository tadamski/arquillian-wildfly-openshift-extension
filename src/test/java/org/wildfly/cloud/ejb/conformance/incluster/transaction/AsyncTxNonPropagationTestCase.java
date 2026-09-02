package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TxProbeRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TxProbeBean;

/**
 * EJB §4.5.3: "The client's transaction context does not propagate with an
 * asynchronous method invocation."
 *
 * Verifies that a caller's active TX is NOT propagated to an @Async EJB
 * method invoked over HTTP. The async method must execute without a TX
 * even though the caller has one active. The caller's TX must remain
 * active and unaffected after the async call completes.
 */
@RunWith(Arquillian.class)
public class AsyncTxNonPropagationTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(TxProbeRemote.class, TxProbeBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    @Test
    @OperateOnDeployment("client")
    public void testAsyncMethodDoesNotSeeTx() throws Exception {
        TxProbeRemote probe = lookupTxProbe();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            // Synchronous call — MANDATORY proves the TX was propagated
            Result<Boolean> syncResult = probe.checkTxMandatory();
            assertNotNull(syncResult);
            assertTrue("Synchronous MANDATORY call must see the active TX",
                    syncResult.getValue());

            // Async call — TX must NOT propagate (§4.5.3)
            Future<Result<Boolean>> future = probe.asyncCheckTx();
            Result<Boolean> asyncResult = future.get(30, TimeUnit.SECONDS);
            assertNotNull(asyncResult);
            assertFalse("Async method must NOT see the caller's TX (§4.5.3)",
                    asyncResult.getValue());

            // Caller's TX must still be active
            assertTrue("Caller's TX must remain active after async call",
                    utx.getStatus() == Status.STATUS_ACTIVE);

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
    public void testAsyncWithoutTxAlsoSeesNoTx() throws Exception {
        TxProbeRemote probe = lookupTxProbe();

        Future<Result<Boolean>> future = probe.asyncCheckTx();
        Result<Boolean> result = future.get(30, TimeUnit.SECONDS);
        assertNotNull(result);
        assertFalse("Async method without caller TX must not see a TX",
                result.getValue());
    }
}
