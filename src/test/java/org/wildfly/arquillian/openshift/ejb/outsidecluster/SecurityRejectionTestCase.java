package org.wildfly.arquillian.openshift.ejb.outsidecluster;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.ejb.EJBAccessException;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.cluster.bean.SecuredBeanRemote;
import org.wildfly.arquillian.openshift.incluster.http.bean.CallerIdentity;
import org.wildfly.arquillian.openshift.profile.OutsideClusterEjbAbstractTestCase;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;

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
