package org.wildfly.arquillian.openshift.cluster;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;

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

/**
 * Tests that the security authentication context survives pod failover. Verifies
 * the caller principal before killing a pod, then re-looks up the bean and confirms
 * the same principal is received on a different node after failover.
 */
@RunWith(Arquillian.class)
public class SecuredEjbFailoverTestCase extends InClusterEjbAbstractTestCase {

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
        KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, node1);
        KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, node1, 60_000);

        CallerIdentity bean2 = lookupCallerIdentity();
        String principal2 = authContext.runCallable(bean2::getCallerPrincipal);
        String node2 = authContext.runCallable(bean2::getNodeName);

        assertNotNull("Principal should not be null after failover", principal2);
        assertEquals("Security context should survive failover", PRINCIPAL, principal2);
        assertNotEquals("Should be on a different node after failover", node1, node2);
    }
}
