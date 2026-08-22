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
import org.wildfly.arquillian.openshift.cluster.bean.SyncCounter;
import org.wildfly.arquillian.openshift.cluster.bean.SyncCounterBean;
import org.wildfly.arquillian.openshift.cluster.bean.TestAppException;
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
        war.addClasses(AsyncEchoRemote.class, ForwardingRemote.class, BackendEchoRemote.class);
        war.addClasses(PassivationRemote.class);
        war.addClasses(SyncCounter.class);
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
        jar.addClasses(BmtRemote.class, BmtBean.class);
        jar.addClasses(TimeoutStatefulRemote.class, TimeoutStatefulBean.class);
        jar.addClasses(RemovableRemote.class, RemovableBean.class);
        jar.addClasses(ExceptionThrower.class, ExceptionBean.class, TestAppException.class);
        jar.addClasses(AsyncEchoRemote.class, AsyncEchoBean.class);
        jar.addClasses(ForwardingRemote.class, ForwardingBean.class);
        jar.addClasses(PassivationRemote.class, PassivationBean.class);
        jar.addClasses(SyncCounter.class, SyncCounterBean.class);
        jar.addClasses(ContextDataEcho.class, ContextDataEchoBean.class, ContextDataInterceptor.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    protected Incrementor lookupIncrementor(String beanName, boolean stateful) throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            String jndi = "java:service/" + beanName + "!" + Incrementor.class.getName();
            if (stateful) {
                jndi += "?stateful=true";
            }
            return (Incrementor) ic.lookup(jndi);
        });
    }

    protected StatefulRemote lookupStatefulBean() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (StatefulRemote) ic.lookup("java:service/StatefulBean!"
                    + StatefulRemote.class.getName() + "?stateful=true");
        });
    }

    protected CallerIdentity lookupCallerIdentity() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (CallerIdentity) ic.lookup("java:service/CallerIdentityBean!"
                    + CallerIdentity.class.getName());
        });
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
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (MandatoryCounter) ic.lookup("java:service/MandatoryCounterBean!"
                    + MandatoryCounter.class.getName());
        });
    }

    protected BmtRemote lookupBmtBean() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (BmtRemote) ic.lookup("java:service/BmtBean!"
                    + BmtRemote.class.getName());
        });
    }

    protected TimeoutStatefulRemote lookupTimeoutStatefulBean() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (TimeoutStatefulRemote) ic.lookup("java:service/TimeoutStatefulBean!"
                    + TimeoutStatefulRemote.class.getName() + "?stateful=true");
        });
    }

    protected RemovableRemote lookupRemovableBean() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (RemovableRemote) ic.lookup("java:service/RemovableBean!"
                    + RemovableRemote.class.getName() + "?stateful=true");
        });
    }

    protected ExceptionThrower lookupExceptionBean() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (ExceptionThrower) ic.lookup("java:service/ExceptionBean!"
                    + ExceptionThrower.class.getName());
        });
    }

    protected AsyncEchoRemote lookupAsyncEcho() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (AsyncEchoRemote) ic.lookup("java:service/AsyncEchoBean!"
                    + AsyncEchoRemote.class.getName());
        });
    }

    protected ForwardingRemote lookupForwardingBean() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (ForwardingRemote) ic.lookup("java:service/ForwardingBean!"
                    + ForwardingRemote.class.getName());
        });
    }

    protected PassivationRemote lookupPassivationBean() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (PassivationRemote) ic.lookup("java:service/PassivationBean!"
                    + PassivationRemote.class.getName() + "?stateful=true");
        });
    }

    protected SyncCounter lookupSyncCounter() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (SyncCounter) ic.lookup("java:service/SyncCounterBean!"
                    + SyncCounter.class.getName());
        });
    }

    protected ContextDataEcho lookupContextDataEcho() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://service-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (ContextDataEcho) ic.lookup("java:service/ContextDataEchoBean!"
                    + ContextDataEcho.class.getName());
        });
    }
}
