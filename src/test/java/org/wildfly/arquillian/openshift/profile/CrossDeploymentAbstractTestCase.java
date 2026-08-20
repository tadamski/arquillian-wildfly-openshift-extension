package org.wildfly.arquillian.openshift.profile;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.cluster.bean.BackendEchoBean;
import org.wildfly.arquillian.openshift.cluster.bean.BackendEchoRemote;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;

@RunWith(Arquillian.class)
public abstract class CrossDeploymentAbstractTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "backend")
    public static WildFlyServerDescriptor backend() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "backend.jar");
        jar.addClasses(BackendEchoRemote.class, BackendEchoBean.class, Result.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(1)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    protected BackendEchoRemote lookupBackendEcho() throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL)
                .usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY, "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, "http://backend-haproxy." + Constants.OPENSHIFT_NAMESPACE
                    + ".svc.cluster.local:8080/wildfly-services");
            table.put(Context.SECURITY_PRINCIPAL, PRINCIPAL);
            table.put(Context.SECURITY_CREDENTIALS, PASSWORD);

            InitialContext ic = new InitialContext(table);
            return (BackendEchoRemote) ic.lookup("java:backend/BackendEchoBean!"
                    + BackendEchoRemote.class.getName());
        });
    }
}
