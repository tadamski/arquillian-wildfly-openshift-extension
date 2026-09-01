package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.incluster.failover.KubernetesHelper;
import org.wildfly.arquillian.openshift.incluster.http.bean.CallerIdentity;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.incluster.http.bean.CallerIdentityBean;

/**
 * Tests that the security authentication context works after pod recovery.
 * Verifies the caller principal before killing a pod, then after pod recovery
 * confirms the same principal is received via fresh lookup.
 */
@RunWith(Arquillian.class)
public class SecuredEjbFailoverTestCase extends InClusterEjbAbstractTestCase {

    private static final String NS = Constants.OPENSHIFT_NAMESPACE;

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(CallerIdentity.class, CallerIdentityBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testSecurityContextSurvivesFailover() throws Exception {
        CallerIdentity bean = lookupCallerIdentity();

        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL).usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        String principal1 = authContext.runCallable(bean::getCallerPrincipal);
        assertNotNull("Principal should not be null before failover", principal1);
        assertEquals(PRINCIPAL, principal1);

        String node1 = authContext.runCallable(bean::getNodeName);
        assertNotNull("Node should not be null", node1);

        System.out.println("Deleting pod " + node1);
        KubernetesHelper.deletePod(NS, node1);
        KubernetesHelper.waitForPodTermination(NS, node1, 60_000);

        // Strict proxy: old bean holds dead-pod affinity — must fail-closed
        boolean failClosed = false;
        try {
            authContext.runCallable(bean::getCallerPrincipal);
        } catch (Exception e) {
            failClosed = true;
            System.out.println("Fail-closed as expected: " + e.getClass().getSimpleName());
        }
        assertTrue("Strict proxy must fail-closed when target pod is down", failClosed);

        // Wait for pod recovery and archive redeploy
        KubernetesHelper.waitForPodReady(NS, node1, 120_000);
        KubernetesHelper.redeployArchiveOnPod(NS, "service", "service.jar",
                node1, PRINCIPAL, PASSWORD);
        Thread.sleep(3_000);

        // Fresh lookup — security context must work after pod recovery
        CallerIdentity bean2 = lookupCallerIdentity();
        String principal2 = authContext.runCallable(bean2::getCallerPrincipal);
        assertNotNull("Principal should not be null after recovery", principal2);
        assertEquals("Security context must work after pod recovery", PRINCIPAL, principal2);
    }
}
