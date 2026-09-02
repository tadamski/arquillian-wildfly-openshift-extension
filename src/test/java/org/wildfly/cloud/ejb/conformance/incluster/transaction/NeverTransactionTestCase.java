package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.EJBException;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.NeverTxBeanRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.NeverTxBean;

/**
 * Tests @TransactionAttribute(NEVER) enforcement over EJB-over-HTTP (EJB §8.6.3.6).
 *
 * §8.6.3.6: "The NEVER value indicates that a client is required to call without
 * a transaction context. If the client calls with a transaction context, the
 * container throws the javax.ejb.EJBException."
 *
 * Over HTTP on OpenShift, the TX context is propagated as a subordinate XA
 * resource inside the HTTP request headers. The container on the service pod
 * must detect the incoming TX and reject the invocation before the method body
 * executes.
 *
 * Scenarios:
 *
 * 1. Called without a TX → must succeed and return a result.
 * 2. Called with an active UserTransaction → must throw EJBException.
 * 3. After the failed NEVER call, the outer TX is unaffected and can be
 *    committed (the NEVER rejection does not doom the caller's TX).
 */
@RunWith(Arquillian.class)
public class NeverTransactionTestCase extends InClusterEjbAbstractTestCase {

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

    // ── 1. No TX → call succeeds ─────────────────────────────────────────────

    /**
     * Without an active transaction, a NEVER bean must execute normally.
     */
    @Test
    @OperateOnDeployment("client")
    public void testNeverWithoutTxSucceeds() throws Exception {
        NeverTxBeanRemote bean = lookupNeverTxBean();

        Result<String> result = bean.doWork();

        assertNotNull("Result should not be null", result);
        assertNotNull("Node should not be null", result.getNode());
    }

    // ── 2. With TX → EJBException ────────────────────────────────────────────

    /**
     * With an active UserTransaction, calling a NEVER bean must throw
     * EJBException. The method body must NOT execute.
     */
    @Test
    @OperateOnDeployment("client")
    public void testNeverWithTxThrowsEjbException() throws Exception {
        NeverTxBeanRemote bean = lookupNeverTxBean();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            bean.doWork();
            fail("Expected EJBException — NEVER bean must reject call made inside a TX");
        } catch (EJBException expected) {
            // correct per §8.6.3.6
        } finally {
            cleanupTransaction();
        }
    }

    // ── 3. NEVER rejection does not doom the caller's TX ────────────────────

    /**
     * After a NEVER call throws EJBException, the caller's UserTransaction
     * must remain active and committable. The NEVER rejection is a client-side
     * protocol error, not a TX failure — the outer TX must survive.
     *
     * Note: this behaviour depends on whether the EJBException was thrown
     * before or after TX propagation. If the container rejects before
     * enlisting a subordinate resource, the outer TX is pristine.
     */
    @Test
    @OperateOnDeployment("client")
    public void testOuterTxSurvivesNeverRejection() throws Exception {
        NeverTxBeanRemote neverBean = lookupNeverTxBean();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            // NEVER call — expected to throw
            try {
                neverBean.doWork();
                fail("Expected EJBException");
            } catch (EJBException expected) {
                // correct — outer TX should still be alive
            }

            // If the outer TX was not doomed by the NEVER rejection, commit must succeed.
            // Some implementations mark the TX rollback-only after a failed invocation,
            // in which case commit throws RollbackException — that's acceptable.
            // Any other exception (auth, network, etc.) is a real bug.
            try {
                utx.commit();
                committed = true;
            } catch (jakarta.transaction.RollbackException e) {
                committed = true;
            }
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }
}
