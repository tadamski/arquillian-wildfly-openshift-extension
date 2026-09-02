package org.wildfly.cloud.ejb.conformance.incluster.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentity;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentityBean;

/**
 * Tests that the security principal is correctly propagated from the client to the
 * remote EJB over HTTP. Expects the caller principal on the server side to match
 * the configured authentication identity ("alice").
 */
@RunWith(Arquillian.class)
public class CallerPrincipalPropagationTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(CallerIdentity.class, CallerIdentityBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testCallerPrincipalPropagation() throws Exception {
        CallerIdentity bean = lookupCallerIdentity();

        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL).usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);
        String principal = authContext.runCallable(bean::getCallerPrincipal);

        assertNotNull("Caller principal should not be null", principal);
        assertEquals("Caller principal should be propagated", PRINCIPAL, principal);
    }
}
