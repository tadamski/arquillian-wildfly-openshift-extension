package org.wildfly.arquillian.openshift.profile;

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
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.wildfly.arquillian.openshift.cluster.bean.BackendEchoRemote;
import org.wildfly.arquillian.openshift.cluster.bean.AsyncEchoBean;
import org.wildfly.arquillian.openshift.cluster.bean.AsyncEchoRemote;
import org.wildfly.arquillian.openshift.cluster.bean.BmtBean;
import org.wildfly.arquillian.openshift.cluster.bean.BmtRemote;
import org.wildfly.arquillian.openshift.cluster.bean.ExceptionBean;
import org.wildfly.arquillian.openshift.cluster.bean.ExceptionThrower;
import org.wildfly.arquillian.openshift.cluster.bean.ForwardingBean;
import org.wildfly.arquillian.openshift.cluster.bean.ForwardingRemote;
import org.wildfly.arquillian.openshift.cluster.bean.PassivationBean;
import org.wildfly.arquillian.openshift.cluster.bean.PassivationRemote;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounter;
import org.wildfly.arquillian.openshift.cluster.bean.MandatoryCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.RemovableBean;
import org.wildfly.arquillian.openshift.cluster.bean.RemovableRemote;
import org.wildfly.arquillian.openshift.cluster.bean.ContextDataEcho;
import org.wildfly.arquillian.openshift.cluster.bean.ContextDataEchoBean;
import org.wildfly.arquillian.openshift.cluster.bean.ContextDataInterceptor;
import org.wildfly.arquillian.openshift.cluster.bean.AppExceptionThrowerBean;
import org.wildfly.arquillian.openshift.cluster.bean.AppExceptionThrowerRemote;
import org.wildfly.arquillian.openshift.cluster.bean.NeverTxBean;
import org.wildfly.arquillian.openshift.cluster.bean.NeverTxBeanRemote;
import org.wildfly.arquillian.openshift.cluster.bean.SecuredBean;
import org.wildfly.arquillian.openshift.cluster.bean.SecuredBeanRemote;
import org.wildfly.arquillian.openshift.cluster.bean.SessionSyncBean;
import org.wildfly.arquillian.openshift.cluster.bean.SessionSyncBeanRemote;
import org.wildfly.arquillian.openshift.cluster.bean.SingletonCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.SingletonCounterRemote;
import org.wildfly.arquillian.openshift.cluster.bean.RequiresNewCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.RequiresNewCounterRemote;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackAppException;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackMarkerBean;
import org.wildfly.arquillian.openshift.cluster.bean.RollbackMarkerRemote;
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

/**
 * Base profile for in-cluster EJB-over-HTTP tests. Defines two deployments: a client
 * WAR (test executor) and a service JAR (all EJB beans, 2 replicas). Provides JNDI
 * lookup helpers for all bean types. Most cluster/ and failover/ tests extend this.
 */
@RunWith(Arquillian.class)
public abstract class InClusterEjbAbstractTestCase {

    protected static final String PRINCIPAL = "alice";
    protected static final String PASSWORD = "topsecret";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addPackages(false,
                "org.wildfly.arquillian.openshift.profile",
                "org.wildfly.arquillian.openshift.cluster",
                "org.wildfly.arquillian.openshift.incluster.failover",
                "org.wildfly.arquillian.openshift.incluster.transaction.affinity");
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
        jar.addClasses(AppExceptionThrowerRemote.class, AppExceptionThrowerBean.class, RollbackAppException.class);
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
        jar.addClasses(ContextDataEcho.class, ContextDataEchoBean.class, ContextDataInterceptor.class);
        jar.addClasses(TransactionCheckerRemote.class, TransactionCheckerBean.class);
        jar.addClasses(TxProbeRemote.class, TxProbeBean.class);
        jar.addClasses(LockingSingletonRemote.class, LockingSingletonBean.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    // ── JNDI helper ─────────────────────────────────────────────────────────

    /**
     * Creates an authenticated InitialContext pointing at the given service's
     * HAProxy endpoint. All lookup helpers delegate to this method.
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
            table.put(Context.PROVIDER_URL, "http://" + serviceName + "-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);
            return new InitialContext(table);
        });
    }

    // ── Bean lookup helpers ──────────────────────────────────────────────────

    protected Incrementor lookupIncrementor(String beanName, boolean stateful) throws Exception {
        InitialContext ic = createInitialContext("service");
        String jndi = "java:service/" + beanName + "!" + Incrementor.class.getName();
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
        InitialContext ic = createInitialContext("service");
        return (SessionSyncBeanRemote) ic.lookup("java:service/SessionSyncBean!"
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
