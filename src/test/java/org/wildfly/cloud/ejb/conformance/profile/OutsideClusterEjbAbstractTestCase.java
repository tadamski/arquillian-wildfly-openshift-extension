package org.wildfly.cloud.ejb.conformance.profile;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.RunAsClient;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AppExceptionThrowerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AsyncEchoRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.BmtRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ContextDataEcho;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ExceptionThrower;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ForwardingRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.LockingSingletonRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounter;
import org.wildfly.cloud.ejb.conformance.incluster.bean.NeverTxBeanRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.PassivationRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RemovableRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RequiresNewCounterRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RollbackAppException;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RollbackMarkerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SecuredBeanRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SessionSyncBeanRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SingletonCounterRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SyncCounter;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TestAppException;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TimeoutStatefulRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TransactionCheckerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TxProbeRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.incluster.http.bean.CallerIdentity;
import org.wildfly.cloud.ejb.conformance.incluster.stateful.StatefulRemote;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;
import org.wildfly.transaction.client.RemoteTransactionContext;

/**
 * Base profile for <em>outside-cluster</em> EJB-over-HTTP tests.
 *
 * <p>Deploys a single service JAR (all EJB beans, 2 replicas) as a
 * {@link WildFlyServerDescriptor}.  All tests that extend this class run
 * {@code @RunAsClient} — the test JVM is outside the OpenShift cluster and
 * reaches the service through the OpenShift Route.</p>
 *
 * <p>The route host is resolved from the system property
 * {@code wildfly.test.route.host} (default:
 * {@code service-route-wildfly-testsuite.apps-crc.testing}).
 * Set this property when running against a non-CRC cluster.</p>
 *
 * <p>The {@code UserTransaction} is obtained remotely via the same route URL —
 * this requires {@code wildfly-config.xml} (on the test classpath) to configure
 * Elytron authentication so the wildfly-http-transaction-client can authenticate
 * the 2PC callbacks.</p>
 */
@RunWith(Arquillian.class)
@RunAsClient
public abstract class OutsideClusterEjbAbstractTestCase {

    /** System property that carries the route hostname for this test run. */
    public static final String ROUTE_HOST_PROPERTY = "wildfly.test.route.host";

    /** Default CRC route hostname for the service deployment. */
    private static final String DEFAULT_ROUTE_HOST =
            "service-route-wildfly-testsuite.apps-crc.testing";

    protected static final String PRINCIPAL = "alice";
    protected static final String PASSWORD = "topsecret";

    protected static WildFlyServerDescriptor serviceDescriptor(JavaArchive jar) {
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    // ── Route URL helpers ────────────────────────────────────────────────────

    /**
     * Returns the base EJB-over-HTTP provider URL for the service, via its
     * OpenShift Route.  Reads {@value #ROUTE_HOST_PROPERTY}; falls back to the
     * CRC default.
     */
    protected static String routeProviderUrl() {
        String host = System.getProperty(ROUTE_HOST_PROPERTY, DEFAULT_ROUTE_HOST);
        return "http://" + host + "/wildfly-services";
    }

    // ── JNDI helpers ─────────────────────────────────────────────────────────

    /**
     * Creates an authenticated {@link InitialContext} pointing at the service
     * via the OpenShift Route.  All bean-lookup helpers delegate to this method.
     */
    protected InitialContext createInitialContext() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY,
                    "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, routeProviderUrl());
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);
            return new InitialContext(table);
        });
    }

    /**
     * Returns a {@link UserTransaction} backed by the wildfly-transaction-client.
     * {@code java:jboss/UserTransaction} is a server-local binding and is not
     * exported over the HTTP naming protocol; {@link RemoteTransactionContext}
     * is the correct mechanism for outside-cluster clients.
     */
    protected UserTransaction lookupUserTransaction() throws Exception {
        return RemoteTransactionContext.getInstance().getUserTransaction();
    }

    /** Rolls back any active transaction, ignoring errors. */
    protected void cleanupTransaction() {
        try {
            UserTransaction utx = lookupUserTransaction();
            int status = utx.getStatus();
            if (status != Status.STATUS_NO_TRANSACTION) {
                utx.rollback();
            }
        } catch (Exception ignored) {}
    }

    // ── Bean lookup helpers ──────────────────────────────────────────────────

    protected Incrementor lookupIncrementor(String beanName, boolean stateful) throws Exception {
        InitialContext ic = createInitialContext();
        String jndi = "java:service/" + beanName + "!" + Incrementor.class.getName();
        if (stateful) {
            jndi += "?stateful=true";
        }
        return (Incrementor) ic.lookup(jndi);
    }

    protected StatefulRemote lookupStatefulBean() throws Exception {
        return (StatefulRemote) createInitialContext().lookup(
                "java:service/StatefulBean!" + StatefulRemote.class.getName() + "?stateful=true");
    }

    protected CallerIdentity lookupCallerIdentity() throws Exception {
        return (CallerIdentity) createInitialContext().lookup(
                "java:service/CallerIdentityBean!" + CallerIdentity.class.getName());
    }

    protected MandatoryCounter lookupMandatoryCounter() throws Exception {
        return (MandatoryCounter) createInitialContext().lookup(
                "java:service/MandatoryCounterBean!" + MandatoryCounter.class.getName());
    }

    protected BmtRemote lookupBmtBean() throws Exception {
        return (BmtRemote) createInitialContext().lookup(
                "java:service/BmtBean!" + BmtRemote.class.getName());
    }

    protected TimeoutStatefulRemote lookupTimeoutStatefulBean() throws Exception {
        return (TimeoutStatefulRemote) createInitialContext().lookup(
                "java:service/TimeoutStatefulBean!"
                + TimeoutStatefulRemote.class.getName() + "?stateful=true");
    }

    protected RemovableRemote lookupRemovableBean() throws Exception {
        return (RemovableRemote) createInitialContext().lookup(
                "java:service/RemovableBean!"
                + RemovableRemote.class.getName() + "?stateful=true");
    }

    protected ExceptionThrower lookupExceptionBean() throws Exception {
        return (ExceptionThrower) createInitialContext().lookup(
                "java:service/ExceptionBean!" + ExceptionThrower.class.getName());
    }

    protected AsyncEchoRemote lookupAsyncEcho() throws Exception {
        return (AsyncEchoRemote) createInitialContext().lookup(
                "java:service/AsyncEchoBean!" + AsyncEchoRemote.class.getName());
    }

    protected ForwardingRemote lookupForwardingBean() throws Exception {
        return (ForwardingRemote) createInitialContext().lookup(
                "java:service/ForwardingBean!" + ForwardingRemote.class.getName());
    }

    protected PassivationRemote lookupPassivationBean() throws Exception {
        return (PassivationRemote) createInitialContext().lookup(
                "java:service/PassivationBean!"
                + PassivationRemote.class.getName() + "?stateful=true");
    }

    protected SyncCounter lookupSyncCounter() throws Exception {
        return (SyncCounter) createInitialContext().lookup(
                "java:service/SyncCounterBean!" + SyncCounter.class.getName());
    }

    protected ContextDataEcho lookupContextDataEcho() throws Exception {
        return (ContextDataEcho) createInitialContext().lookup(
                "java:service/ContextDataEchoBean!" + ContextDataEcho.class.getName());
    }

    protected RequiresNewCounterRemote lookupRequiresNewCounter() throws Exception {
        return (RequiresNewCounterRemote) createInitialContext().lookup(
                "java:service/RequiresNewCounterBean!"
                + RequiresNewCounterRemote.class.getName());
    }

    protected RollbackMarkerRemote lookupRollbackMarker() throws Exception {
        return (RollbackMarkerRemote) createInitialContext().lookup(
                "java:service/RollbackMarkerBean!"
                + RollbackMarkerRemote.class.getName());
    }

    protected AppExceptionThrowerRemote lookupAppExceptionThrower() throws Exception {
        return (AppExceptionThrowerRemote) createInitialContext().lookup(
                "java:service/AppExceptionThrowerBean!"
                + AppExceptionThrowerRemote.class.getName());
    }

    protected NeverTxBeanRemote lookupNeverTxBean() throws Exception {
        return (NeverTxBeanRemote) createInitialContext().lookup(
                "java:service/NeverTxBean!" + NeverTxBeanRemote.class.getName());
    }

    protected SecuredBeanRemote lookupSecuredBean() throws Exception {
        return (SecuredBeanRemote) createInitialContext().lookup(
                "java:service/SecuredBean!" + SecuredBeanRemote.class.getName());
    }

    protected SingletonCounterRemote lookupSingletonCounter() throws Exception {
        return (SingletonCounterRemote) createInitialContext().lookup(
                "java:service/SingletonCounterBean!"
                + SingletonCounterRemote.class.getName());
    }

    protected SessionSyncBeanRemote lookupSessionSyncBean() throws Exception {
        return (SessionSyncBeanRemote) createInitialContext().lookup(
                "java:service/SessionSyncBean!"
                + SessionSyncBeanRemote.class.getName() + "?stateful=true");
    }

    protected TransactionCheckerRemote lookupTransactionChecker() throws Exception {
        return (TransactionCheckerRemote) createInitialContext().lookup(
                "java:service/TransactionCheckerBean!"
                + TransactionCheckerRemote.class.getName());
    }

    protected TxProbeRemote lookupTxProbe() throws Exception {
        return (TxProbeRemote) createInitialContext().lookup(
                "java:service/TxProbeBean!"
                + TxProbeRemote.class.getName());
    }

    protected LockingSingletonRemote lookupLockingSingleton() throws Exception {
        return (LockingSingletonRemote) createInitialContext().lookup(
                "java:service/LockingSingletonBean!"
                + LockingSingletonRemote.class.getName());
    }
}
