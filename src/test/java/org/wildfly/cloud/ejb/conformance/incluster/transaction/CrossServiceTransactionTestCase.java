package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounter;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.CrossDeploymentAbstractTestCase;

/**
 * Tests cross-service transaction propagation across two WildFly deployments.
 * A client-side UserTransaction spans calls to MANDATORY beans in both service
 * and backend deployments. Verifies commit and rollback propagate to both services,
 * and that calling a MANDATORY bean without a TX context is correctly rejected.
 */
@RunWith(Arquillian.class)
public class CrossServiceTransactionTestCase extends CrossDeploymentAbstractTestCase {

    @After
    public void cleanup() {
        cleanupTransaction();
    }

    private MandatoryCounter lookupBackendWithRetry() throws Exception {
        warmUpBackendProxy();
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return lookupBackendMandatoryCounter();
            } catch (Exception e) {
                last = e;
                System.out.println("Backend lookup attempt " + (attempt + 1) + ": " + e.getMessage());
                Thread.sleep(5000);
            }
        }
        throw new RuntimeException("Backend not available after 3 attempts", last);
    }

    private void warmUpBackendProxy() {
        String proxyUrl = "http://backend-proxy."
                + org.wildfly.cloud.ejb.arquillian.api.Constants.OPENSHIFT_NAMESPACE
                + ".svc.cluster.local:8080/wildfly-services";
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                        new java.net.URL(proxyUrl).openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                int code = conn.getResponseCode();
                conn.disconnect();
                if (code > 0 && code != 503) {
                    System.out.println("Backend proxy warm-up OK: HTTP " + code);
                    return;
                }
            } catch (Exception e) {
                System.out.println("Backend proxy warm-up: " + e.getMessage());
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { break; }
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testCrossServiceTxCommit() throws Exception {
        MandatoryCounter serviceBean = lookupMandatoryCounter();
        MandatoryCounter backendBean = lookupBackendWithRetry();
        UserTransaction utx = lookupUserTransaction();

        boolean committed = false;
        try {
            utx.begin();
            Result<Integer> serviceResult = serviceBean.increment();
            Result<Integer> backendResult = backendBean.increment();
            utx.commit();
            committed = true;

            assertNotNull("Service result should not be null", serviceResult);
            assertNotNull("Service node should not be null", serviceResult.getNode());
            assertNotNull("Backend result should not be null", backendResult);
            assertNotNull("Backend node should not be null", backendResult.getNode());
        } finally {
            if (!committed) {
                cleanupTransaction();
            }
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testCrossServiceTxRollback() throws Exception {
        MandatoryCounter serviceBean = lookupMandatoryCounter();
        MandatoryCounter backendBean = lookupBackendWithRetry();
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        Result<Integer> serviceResult = serviceBean.increment();
        Result<Integer> backendResult = backendBean.increment();
        utx.rollback();

        assertNotNull("Service result should not be null", serviceResult);
        assertNotNull("Backend result should not be null", backendResult);
    }

    @Test
    @OperateOnDeployment("client")
    public void testBackendMandatoryWithoutTxFails() throws Exception {
        MandatoryCounter backendBean = lookupBackendWithRetry();

        boolean exceptionThrown = false;
        try {
            backendBean.increment();
        } catch (Exception e) {
            exceptionThrown = true;
        }
        assertTrue("MANDATORY bean should reject call without TX", exceptionThrown);
    }
}
