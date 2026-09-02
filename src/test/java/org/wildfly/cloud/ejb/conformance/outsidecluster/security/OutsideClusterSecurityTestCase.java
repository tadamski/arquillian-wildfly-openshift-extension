package org.wildfly.cloud.ejb.conformance.outsidecluster.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.ejb.EJBAccessException;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SecuredBeanRemote;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentity;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SecuredBean;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentityBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Outside-cluster: tests security enforcement for EJB calls that originate
 * from outside the cluster and reach the service through the OpenShift Route.
 *
 * <p>This is a dedicated outside-cluster security test focused on the HTTP
 * authentication/authorisation path through the route, not the in-cluster
 * HAProxy path.  Three scenarios are covered:</p>
 *
 * <ol>
 *   <li>Authenticated principal ("alice") is propagated correctly through the route.</li>
 *   <li>Wrong credentials are rejected by the route — authentication fails.</li>
 *   <li>Calls to a {@code @RolesAllowed} bean fail with {@link EJBAccessException}
 *       even when the HTTP authentication itself succeeds (alice has no roles).</li>
 * </ol>
 */
@RunWith(Arquillian.class)
public class OutsideClusterSecurityTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(CallerIdentity.class, CallerIdentityBean.class,
                SecuredBeanRemote.class, SecuredBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    /** Authenticated alice can reach a {@code @PermitAll} bean through the route. */
    @Test
    public void testAuthenticatedPrincipalPropagatedThroughRoute() throws Exception {
        CallerIdentity bean = lookupCallerIdentity();

        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL).usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        String principal = authContext.runCallable(bean::getCallerPrincipal);
        assertNotNull("Principal must not be null", principal);
        assertEquals("Principal must match the configured identity", PRINCIPAL, principal);
    }

    /** Wrong credentials for an outside-cluster call must be rejected. */
    @Test
    public void testWrongCredentialsRejectedThroughRoute() throws Exception {
        AuthenticationConfiguration wrongCreds = AuthenticationConfiguration.empty()
                .useName("nobody").usePassword("wrongpass");
        AuthenticationContext wrongCtx = AuthenticationContext.empty()
                .with(MatchRule.ALL, wrongCreds);

        boolean rejected = false;
        try {
            CallerIdentity bean = wrongCtx.runCallable(() -> {
                Hashtable<String, String> table = new Hashtable<>();
                table.put(Context.INITIAL_CONTEXT_FACTORY,
                        "org.wildfly.naming.client.WildFlyInitialContextFactory");
                table.put(Context.PROVIDER_URL, routeProviderUrl());
                InitialContext ic = new InitialContext(table);
                return (CallerIdentity) ic.lookup(
                        "java:service/CallerIdentityBean!"
                        + CallerIdentity.class.getName());
            });
            bean.getCallerPrincipal();
        } catch (Exception e) {
            rejected = true;
            System.out.println("Wrong-credentials call rejected: "
                    + e.getClass().getSimpleName());
        }
        if (!rejected) {
            fail("Expected wrong credentials to be rejected through the route");
        }
    }

    /** {@code @RolesAllowed} is enforced even for outside-cluster authenticated callers. */
    @Test
    public void testRolesAllowedEnforcedThroughRoute() throws Exception {
        SecuredBeanRemote bean = lookupSecuredBean();
        try {
            bean.pingUser();
            fail("Expected EJBAccessException — alice has no 'user' role");
        } catch (EJBAccessException expected) {
        } catch (Exception e) {
            Throwable cause = e.getCause();
            while (cause != null) {
                if (cause instanceof EJBAccessException) return;
                cause = cause.getCause();
            }
            fail("Expected EJBAccessException but got: " + e.getClass().getName());
        }
    }
}
