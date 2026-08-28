package org.wildfly.arquillian.openshift.profile;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.RunAsClient;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.cluster.bean.AppExceptionThrowerBean;
import org.wildfly.arquillian.openshift.cluster.bean.AppExceptionThrowerRemote;
import org.wildfly.arquillian.openshift.cluster.bean.AsyncEchoBean;
import org.wildfly.arquillian.openshift.cluster.bean.AsyncEchoRemote;
import org.wildfly.arquillian.openshift.cluster.bean.BackendEchoRemote;
import org.wildfly.arquillian.openshift.cluster.bean.BmtBean;
import org.wildfly.arquillian.openshift.cluster.bean.BmtRemote;
import org.wildfly.arquillian.openshift.cluster.bean.ContextDataEcho;
import org.wildfly.arquillian.openshift.cluster.bean.ContextDataEchoBean;
import org.wildfly.arquillian.openshift.cluster.bean.ContextDataInterceptor;
import org.wildfly.arquillian.openshift.cluster.bean.ExceptionBean;
import org.wildfly.arquillian.openshift.cluster.bean.ExceptionThrower;
import org.wildfly.arquillian.openshift.cluster.bean.ForwardingBean;
import org.wildfly.arquillian.openshift.cluster.bean.ForwardingRemote;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounter;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.NeverTxBean;
import org.wildfly.arquillian.openshift.cluster.bean.NeverTxBeanRemote;
import org.wildfly.arquillian.openshift.cluster.bean.PassivationBean;
import org.wildfly.arquillian.openshift.cluster.bean.PassivationRemote;
import org.wildfly.arquillian.openshift.cluster.bean.RemovableBean;
import org.wildfly.arquillian.openshift.cluster.bean.RemovableRemote;
import org.wildfly.arquillian.openshift.cluster.bean.RequiresNewCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.RequiresNewCounterRemote;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackAppException;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackMarkerBean;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackMarkerRemote;
import org.wildfly.arquillian.openshift.cluster.bean.SecuredBean;
import org.wildfly.arquillian.openshift.cluster.bean.SecuredBeanRemote;
import org.wildfly.arquillian.openshift.cluster.bean.SessionSyncBean;
import org.wildfly.arquillian.openshift.cluster.bean.SessionSyncBeanRemote;
import org.wildfly.arquillian.openshift.cluster.bean.SingletonCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.SingletonCounterRemote;
import org.wildfly.arquillian.openshift.cluster.bean.SyncCounter;
import org.wildfly.arquillian.openshift.cluster.bean.SyncCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.TransactionCheckerBean;
import org.wildfly.arquillian.openshift.cluster.bean.TransactionCheckerRemote;
import org.wildfly.arquillian.openshift.cluster.bean.TestAppException;
import org.wildfly.arquillian.openshift.cluster.bean.TxProbeBean;
import org.wildfly.arquillian.openshift.cluster.bean.TxProbeRemote;
import org.wildfly.arquillian.openshift.cluster.bean.LockingSingletonBean;
import org.wildfly.arquillian.openshift.cluster.bean.LockingSingletonRemote;
import org.wildfly.arquillian.openshift.cluster.bean.TimeoutStatefulBean;
import org.wildfly.arquillian.openshift.cluster.bean.TimeoutStatefulRemote;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.IncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.PassivationDisabledStatefulIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.incluster.failover.bean.SlowStatefulIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.http.bean.CallerIdentity;
import org.wildfly.arquillian.openshift.incluster.http.bean.CallerIdentityBean;
import org.wildfly.arquillian.openshift.incluster.stateful.StatefulBean;
import org.wildfly.arquillian.openshift.incluster.stateful.StatefulRemote;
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

    // ── Single service deployment (no client WAR needed for @RunAsClient) ────

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, Result.class,
                StatefulIncrementorBean.class, StatelessIncrementorBean.class,
                SlowStatefulIncrementorBean.class, PassivationDisabledStatefulIncrementorBean.class);
        jar.addClasses(CallerIdentity.class, CallerIdentityBean.class);
        jar.addClasses(StatefulBean.class, StatefulRemote.class);
        jar.addClasses(MandatoryCounter.class, MandatoryCounterBean.class);
        jar.addClasses(RequiresNewCounterRemote.class, RequiresNewCounterBean.class);
        jar.addClasses(RollbackMarkerRemote.class, RollbackMarkerBean.class);
        jar.addClasses(AppExceptionThrowerRemote.class, AppExceptionThrowerBean.class,
                RollbackAppException.class);
        jar.addClasses(NeverTxBeanRemote.class, NeverTxBean.class);
        jar.addClasses(SecuredBeanRemote.class, SecuredBean.class);
        jar.addClasses(SingletonCounterRemote.class, SingletonCounterBean.class);
        jar.addClasses(SessionSyncBeanRemote.class, SessionSyncBean.class);
        jar.addClasses(BmtRemote.class, BmtBean.class);
        jar.addClasses(TimeoutStatefulRemote.class, TimeoutStatefulBean.class);
        jar.addClasses(RemovableRemote.class, RemovableBean.class);
        jar.addClasses(ExceptionThrower.class, ExceptionBean.class, TestAppException.class);
        jar.addClasses(AsyncEchoRemote.class, AsyncEchoBean.class);
        jar.addClasses(ForwardingRemote.class, ForwardingBean.class);
        jar.addClasses(PassivationRemote.class, PassivationBean.class);
        jar.addClasses(SyncCounter.class, SyncCounterBean.class);
        jar.addClasses(TransactionCheckerRemote.class, TransactionCheckerBean.class);
        jar.addClasses(TxProbeRemote.class, TxProbeBean.class);
        jar.addClasses(LockingSingletonRemote.class, LockingSingletonBean.class);
        jar.addClasses(ContextDataEcho.class, ContextDataEchoBean.class,
                ContextDataInterceptor.class);
        jar.addClasses(BackendEchoRemote.class);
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
