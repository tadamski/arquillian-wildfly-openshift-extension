package org.wildfly.cloud.ejb.conformance.incluster.security;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.ejb.EJBAccessException;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SecuredBeanRemote;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentity;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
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
 * Tests that @RolesAllowed enforcement is correctly applied over EJB-over-HTTP
 * (EJB §17 / Jakarta Security).
 *
 * The server provisions alice with no application roles (alice= in
 * application-roles.properties). So:
 *  - @PermitAll beans succeed for alice (baseline)
 *  - @RolesAllowed("user")  rejects alice → EJBAccessException
 *  - @RolesAllowed("admin") rejects alice → EJBAccessException
 *  - Unauthenticated call (no credentials) → authentication error or
 *    EJBAccessException before the method body executes
 *
 * Scenarios:
 * 1. @PermitAll succeeds for authenticated alice (baseline).
 * 2. @RolesAllowed("user")  rejects alice (wrong/missing role).
 * 3. @RolesAllowed("admin") rejects alice (wrong/missing role).
 * 4. Unauthenticated call rejected before reaching the bean.
 */
@RunWith(Arquillian.class)
public class SecurityRejectionTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(CallerIdentity.class, CallerIdentityBean.class, SecuredBeanRemote.class, SecuredBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    // ── 1. Baseline: @PermitAll succeeds for alice ───────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testPermitAllSucceedsForAuthenticatedUser() throws Exception {
        CallerIdentity bean = lookupCallerIdentity();
        String principal = bean.getCallerPrincipal();
        assertNotNull("Caller principal should not be null", principal);
    }

    // ── 2. @RolesAllowed("user") rejects alice (has no roles) ───────────────

    @Test
    @OperateOnDeployment("client")
    public void testRolesAllowedUserRejectsAlice() throws Exception {
        SecuredBeanRemote bean = lookupSecuredBean();
        try {
            bean.pingUser();
            fail("Expected EJBAccessException — alice has no 'user' role");
        } catch (EJBAccessException expected) {
            // correct: §17 access control enforced over HTTP
        } catch (Exception e) {
            // Some transports wrap EJBAccessException in EJBException; unwrap and check
            Throwable cause = e.getCause();
            while (cause != null) {
                if (cause instanceof EJBAccessException) return; // acceptable
                cause = cause.getCause();
            }
            fail("Expected EJBAccessException but got: " + e.getClass().getName()
                    + ": " + e.getMessage());
        }
    }

    // ── 3. @RolesAllowed("admin") rejects alice ──────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testRolesAllowedAdminRejectsAlice() throws Exception {
        SecuredBeanRemote bean = lookupSecuredBean();
        try {
            bean.pingAdmin();
            fail("Expected EJBAccessException — alice has no 'admin' role");
        } catch (EJBAccessException expected) {
            // correct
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

    // ── 4. Unauthenticated call is rejected ──────────────────────────────────

    /**
     * A lookup with no credentials. The server should reject the invocation
     * with a SecurityException or EJBAccessException before the bean executes.
     */
    @Test
    @OperateOnDeployment("client")
    public void testUnauthenticatedCallIsRejected() throws Exception {
        // Build a lookup with explicit anonymous/no-credential auth context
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
                table.put(Context.PROVIDER_URL, "http://service-proxy."
                        + Constants.OPENSHIFT_NAMESPACE
                        + ".svc.cluster.local:8080/wildfly-services");
                InitialContext ic = new InitialContext(table);
                return (SecuredBeanRemote) ic.lookup("java:service/SecuredBean!"
                        + SecuredBeanRemote.class.getName());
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
