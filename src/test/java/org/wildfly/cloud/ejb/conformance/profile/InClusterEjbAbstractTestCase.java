package org.wildfly.cloud.ejb.conformance.profile;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AppExceptionThrowerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AsyncEchoRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.BackendEchoRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.BmtRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ContextDataEcho;
import org.wildfly.cloud.ejb.conformance.incluster.bean.ContextDataInterceptor;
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

/**
 * Base profile for in-cluster EJB-over-HTTP tests. Defines the client WAR deployment
 * (test executor). Each concrete test class provides its own {@code @Deployment(name = "service")}
 * with only the beans it needs. Provides JNDI lookup helpers and a
 * {@link #serviceDescriptor(JavaArchive)} factory for the shared WildFlyServerDescriptor config.
 */
@RunWith(Arquillian.class)
public abstract class InClusterEjbAbstractTestCase {

    protected static final String PRINCIPAL = "alice";
    protected static final String PASSWORD = "topsecret";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addPackages(false,
                "org.wildfly.cloud.ejb.conformance.profile",
                "org.wildfly.cloud.ejb.conformance.incluster.bean",
                "org.wildfly.cloud.ejb.conformance.incluster.failover",
                "org.wildfly.cloud.ejb.conformance.incluster.transaction.affinity");
        war.addClasses(Incrementor.class, Result.class);
        war.addClasses(CallerIdentity.class);
        war.addClasses(StatefulRemote.class);
        war.addClasses(MandatoryCounter.class, BmtRemote.class,
                TimeoutStatefulRemote.class, RemovableRemote.class,
                ExceptionThrower.class, TestAppException.class);
        war.addClasses(RequiresNewCounterRemote.class);
        war.addClasses(RollbackMarkerRemote.class);
        war.addClasses(AppExceptionThrowerRemote.class, RollbackAppException.class);
        war.addClasses(NeverTxBeanRemote.class);
        war.addClasses(SecuredBeanRemote.class);
        war.addClasses(SingletonCounterRemote.class);
        war.addClasses(SessionSyncBeanRemote.class);
        war.addClasses(AsyncEchoRemote.class, ForwardingRemote.class, BackendEchoRemote.class);
        war.addClasses(PassivationRemote.class);
        war.addClasses(SyncCounter.class);
        war.addClasses(TransactionCheckerRemote.class);
        war.addClasses(TxProbeRemote.class);
        war.addClasses(LockingSingletonRemote.class);
        war.addClasses(ContextDataEcho.class, ContextDataInterceptor.class);
        war.addAsManifestResource("wildfly-config.xml");
        war.addAsManifestResource(new StringAsset(
                "<jboss-deployment-structure xmlns=\"urn:jboss:deployment-structure:1.2\">" +
                "<deployment><dependencies>" +
                "<module name=\"org.jboss.ejb-client\"/>" +
                "</dependencies></deployment>" +
                "</jboss-deployment-structure>"), "jboss-deployment-structure.xml");
        return war;
    }

    protected static WildFlyServerDescriptor serviceDescriptor(JavaArchive jar) {
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    // ── JNDI helper ─────────────────────────────────────────────────────────

    /**
     * Creates an authenticated InitialContext pointing at the given service's
     * operator-provisioned strict-routing proxy endpoint (&lt;service&gt;-proxy).
     * All lookup helpers delegate to this method.
     */
    protected InitialContext createInitialContext(String serviceName) throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://" + serviceName + "-proxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);
            return new InitialContext(table);
        });
    }

    // ── Bean lookup helpers ──────────────────────────────────────────────────

    protected Incrementor lookupIncrementor(String beanName, boolean stateful) throws Exception {
        return lookupIncrementor("service", beanName, stateful);
    }

    /**
     * Same as {@link #lookupIncrementor(String, boolean)} but against a caller-specified
     * deployment/proxy instead of the shared {@code service} one — for tests that own an
     * isolated deployment (e.g. the affinity test) and must not depend on another class's
     * provisioning/teardown of {@code service}.
     */
    protected Incrementor lookupIncrementor(String serviceName, String beanName, boolean stateful) throws Exception {
        InitialContext ic = createInitialContext(serviceName);
        String jndi = "java:" + serviceName + "/" + beanName + "!" + Incrementor.class.getName();
        if (stateful) {
            jndi += "?stateful=true";
        }
        return (Incrementor) ic.lookup(jndi);
    }

    protected StatefulRemote lookupStatefulBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (StatefulRemote) ic.lookup("java:service/StatefulBean!"
                + StatefulRemote.class.getName() + "?stateful=true");
    }

    protected CallerIdentity lookupCallerIdentity() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (CallerIdentity) ic.lookup("java:service/CallerIdentityBean!"
                + CallerIdentity.class.getName());
    }

    protected UserTransaction lookupUserTransaction() throws Exception {
        return (UserTransaction) new InitialContext().lookup("java:jboss/UserTransaction");
    }

    protected void cleanupTransaction() {
        try {
            UserTransaction utx = lookupUserTransaction();
            int status = utx.getStatus();
            if (status != Status.STATUS_NO_TRANSACTION) {
                utx.rollback();
            }
        } catch (Exception ignored) {}
    }

    protected MandatoryCounter lookupMandatoryCounter() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (MandatoryCounter) ic.lookup("java:service/MandatoryCounterBean!"
                + MandatoryCounter.class.getName());
    }

    protected BmtRemote lookupBmtBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (BmtRemote) ic.lookup("java:service/BmtBean!"
                + BmtRemote.class.getName());
    }

    protected TimeoutStatefulRemote lookupTimeoutStatefulBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (TimeoutStatefulRemote) ic.lookup("java:service/TimeoutStatefulBean!"
                + TimeoutStatefulRemote.class.getName() + "?stateful=true");
    }

    protected RemovableRemote lookupRemovableBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (RemovableRemote) ic.lookup("java:service/RemovableBean!"
                + RemovableRemote.class.getName() + "?stateful=true");
    }

    protected ExceptionThrower lookupExceptionBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (ExceptionThrower) ic.lookup("java:service/ExceptionBean!"
                + ExceptionThrower.class.getName());
    }

    protected AsyncEchoRemote lookupAsyncEcho() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (AsyncEchoRemote) ic.lookup("java:service/AsyncEchoBean!"
                + AsyncEchoRemote.class.getName());
    }

    protected ForwardingRemote lookupForwardingBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (ForwardingRemote) ic.lookup("java:service/ForwardingBean!"
                + ForwardingRemote.class.getName());
    }

    protected PassivationRemote lookupPassivationBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (PassivationRemote) ic.lookup("java:service/PassivationBean!"
                + PassivationRemote.class.getName() + "?stateful=true");
    }

    protected SyncCounter lookupSyncCounter() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (SyncCounter) ic.lookup("java:service/SyncCounterBean!"
                + SyncCounter.class.getName());
    }

    protected ContextDataEcho lookupContextDataEcho() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (ContextDataEcho) ic.lookup("java:service/ContextDataEchoBean!"
                + ContextDataEcho.class.getName());
    }

    protected RequiresNewCounterRemote lookupRequiresNewCounter() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (RequiresNewCounterRemote) ic.lookup("java:service/RequiresNewCounterBean!"
                + RequiresNewCounterRemote.class.getName());
    }

    protected RollbackMarkerRemote lookupRollbackMarker() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (RollbackMarkerRemote) ic.lookup("java:service/RollbackMarkerBean!"
                + RollbackMarkerRemote.class.getName());
    }

    protected AppExceptionThrowerRemote lookupAppExceptionThrower() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (AppExceptionThrowerRemote) ic.lookup("java:service/AppExceptionThrowerBean!"
                + AppExceptionThrowerRemote.class.getName());
    }

    protected NeverTxBeanRemote lookupNeverTxBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (NeverTxBeanRemote) ic.lookup("java:service/NeverTxBean!"
                + NeverTxBeanRemote.class.getName());
    }

    protected SecuredBeanRemote lookupSecuredBean() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (SecuredBeanRemote) ic.lookup("java:service/SecuredBean!"
                + SecuredBeanRemote.class.getName());
    }

    protected SingletonCounterRemote lookupSingletonCounter() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (SingletonCounterRemote) ic.lookup("java:service/SingletonCounterBean!"
                + SingletonCounterRemote.class.getName());
    }

    protected SessionSyncBeanRemote lookupSessionSyncBean() throws Exception {
        // SessionSynchronizationTestCase owns a dedicated single-replica "sessionsync" deployment
        // (archive sessionsync.jar → module "sessionsync", proxy "sessionsync-proxy").
        InitialContext ic = createInitialContext("sessionsync");
        return (SessionSyncBeanRemote) ic.lookup("java:sessionsync/SessionSyncBean!"
                + SessionSyncBeanRemote.class.getName() + "?stateful=true");
    }

    protected TransactionCheckerRemote lookupTransactionChecker() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (TransactionCheckerRemote) ic.lookup("java:service/TransactionCheckerBean!"
                + TransactionCheckerRemote.class.getName());
    }

    protected TxProbeRemote lookupTxProbe() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (TxProbeRemote) ic.lookup("java:service/TxProbeBean!"
                + TxProbeRemote.class.getName());
    }

    protected LockingSingletonRemote lookupLockingSingleton() throws Exception {
        InitialContext ic = createInitialContext("service");
        return (LockingSingletonRemote) ic.lookup("java:service/LockingSingletonBean!"
                + LockingSingletonRemote.class.getName());
    }
}
