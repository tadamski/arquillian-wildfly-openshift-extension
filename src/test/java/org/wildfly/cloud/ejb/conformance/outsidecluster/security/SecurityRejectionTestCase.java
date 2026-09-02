package org.wildfly.cloud.ejb.conformance.outsidecluster.security;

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
 * Outside-cluster: tests {@code @RolesAllowed} enforcement through the Route.
 *
 * <ul>
 *   <li>{@code @PermitAll} succeeds for authenticated alice (baseline).</li>
 *   <li>{@code @RolesAllowed("user")} rejects alice (she has no application roles).</li>
 *   <li>{@code @RolesAllowed("admin")} rejects alice.</li>
 *   <li>Unauthenticated call is rejected before reaching the bean.</li>
 * </ul>
 */
@RunWith(Arquillian.class)
public class SecurityRejectionTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(CallerIdentity.class, CallerIdentityBean.class,
                SecuredBeanRemote.class, SecuredBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    public void testPermitAllSucceedsForAuthenticatedUser() throws Exception {
        CallerIdentity bean = lookupCallerIdentity();
        String principal = bean.getCallerPrincipal();
        assertNotNull("Caller principal should not be null", principal);
    }

    @Test
    public void testRolesAllowedUserRejectsAlice() throws Exception {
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
            fail("Expected EJBAccessException but got: " + e.getClass().getName()
                    + ": " + e.getMessage());
        }
    }

    @Test
    public void testRolesAllowedAdminRejectsAlice() throws Exception {
        SecuredBeanRemote bean = lookupSecuredBean();
        try {
            bean.pingAdmin();
            fail("Expected EJBAccessException — alice has no 'admin' role");
        } catch (EJBAccessException expected) {
        } catch (Exception e) {
            Throwable cause = e.getCause();
            while (cause != null) {
                if (cause instanceof EJBAccessException) return;
                cause = cause.getCause();
            }
            fail("Expected EJBAccessException but got: " + e.getClass().getName()
                    + ": " + e.getMessage());
        }
    }

    @Test
    public void testUnauthenticatedCallIsRejected() throws Exception {
        AuthenticationConfiguration anonConfig = AuthenticationConfiguration.empty()
                .useAnonymous();
        AuthenticationContext anonCtx = AuthenticationContext.empty()
                .with(MatchRule.ALL, anonConfig);

        boolean rejected = false;
        try {
            SecuredBeanRemote bean = anonCtx.runCallable(() -> {
                Hashtable<String, String> table = new Hashtable<>();
                table.put(Context.INITIAL_CONTEXT_FACTORY,
                        "org.wildfly.naming.client.WildFlyInitialContextFactory");
                table.put(Context.PROVIDER_URL, routeProviderUrl());
                InitialContext ic = new InitialContext(table);
                return (SecuredBeanRemote) ic.lookup(
                        "java:service/SecuredBean!" + SecuredBeanRemote.class.getName());
            });
            bean.pingUser();
        } catch (Exception e) {
            rejected = true;
            System.out.println("Unauthenticated call rejected with: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        if (!rejected) {
            fail("Expected unauthenticated call to be rejected");
        }
    }
}
