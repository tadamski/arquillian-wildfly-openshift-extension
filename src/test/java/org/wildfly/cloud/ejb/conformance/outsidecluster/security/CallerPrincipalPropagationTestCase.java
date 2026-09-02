package org.wildfly.cloud.ejb.conformance.outsidecluster.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentity;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentityBean;

/**
 * Outside-cluster: tests that the security principal is correctly propagated
 * from an outside-cluster client through the Route to the remote EJB.
 * Expects the caller principal on the server to match the configured identity ("alice").
 */
@RunWith(Arquillian.class)
public class CallerPrincipalPropagationTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(CallerIdentity.class, CallerIdentityBean.class);
        return serviceDescriptor(jar);
    }

    @Test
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
