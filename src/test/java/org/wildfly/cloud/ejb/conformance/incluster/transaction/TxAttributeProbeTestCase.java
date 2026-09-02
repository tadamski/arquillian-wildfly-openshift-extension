package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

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
 * Tests TX attribute SUPPORTS and NOT_SUPPORTED behaviour over EJB-over-HTTP
 * (JTA §3.7 / EJB §8.6.3).
 *
 * SUPPORTS: if the caller has a TX, the method runs in it; otherwise no TX.
 * NOT_SUPPORTED: the container always suspends the caller's TX — the method
 * runs with no TX regardless. After the method returns, the caller's TX is
 * resumed.
 *
 * Over HTTP with HAProxy, TX suspension/resume involves HTTP header
 * management — a distinct code path from REQUIRED/REQUIRES_NEW.
 */
@RunWith(Arquillian.class)
public class TxAttributeProbeTestCase extends InClusterEjbAbstractTestCase {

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

    // ── SUPPORTS ────────────────────────────────────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testSupportsWithTx() throws Exception {
        TxProbeRemote probe = lookupTxProbe();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Boolean> result = probe.checkTxSupports();
            assertNotNull(result);
            assertTrue("SUPPORTS with active TX must see the TX", result.getValue());

            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testSupportsWithoutTx() throws Exception {
        TxProbeRemote probe = lookupTxProbe();

        Result<Boolean> result = probe.checkTxSupports();
        assertNotNull(result);
        assertFalse("SUPPORTS without TX must not see a TX", result.getValue());
    }

    // ── NOT_SUPPORTED ───────────────────────────────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testNotSupportedWithTx() throws Exception {
        TxProbeRemote probe = lookupTxProbe();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Boolean> result = probe.checkTxNotSupported();
            assertNotNull(result);
            assertFalse("NOT_SUPPORTED must suspend the TX — method must not see it",
                    result.getValue());

            // Caller's TX must still be alive after NOT_SUPPORTED returns
            utx.commit();
            committed = true;
        } finally {
            if (!committed) cleanupTransaction();
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testNotSupportedWithoutTx() throws Exception {
        TxProbeRemote probe = lookupTxProbe();

        Result<Boolean> result = probe.checkTxNotSupported();
        assertNotNull(result);
        assertFalse("NOT_SUPPORTED without TX must not see a TX", result.getValue());
    }
}
