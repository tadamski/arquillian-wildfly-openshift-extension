package org.wildfly.arquillian.openshift.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NamingException;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.Constants;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Incrementor;
import org.wildfly.arquillian.openshift.incluster.failover.bean.IncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;

@RunWith(Arquillian.class)
public class StatefulFailoverTestCase {

    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";
    private static final int COUNT = 20;

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(Incrementor.class, Result.class, KubernetesHelper.class);
        return war;
    }

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, Result.class,
                StatefulIncrementorBean.class, StatelessIncrementorBean.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    @Test
    @OperateOnDeployment("client")
    public void testFailover() throws Exception {
        Incrementor bean = lookupStatefulBean();
        try {
            Result<Integer> result = bean.increment();
            String target = result.getNode();
            int count = 1;
            assertEquals(count++, result.getValue().intValue());

            System.out.println("SFSB initial target: " + target);

            for (int i = 0; i < COUNT; i++) {
                result = bean.increment();
                assertEquals(count++, result.getValue().intValue());
                assertEquals("Affinity lost on iteration " + i, target, result.getNode());
            }

            System.out.println("Deleting pod " + target);
            KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, target);
            KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, target, 60_000);

            result = bean.increment();
            String failoverTarget = result.getNode();
            System.out.println("Failover target: " + failoverTarget);

            assertEquals(count++, result.getValue().intValue());
            assertNotEquals("Bean did not failover to a different node", target, failoverTarget);

            for (int i = 0; i < COUNT; i++) {
                result = bean.increment();
                assertEquals(count++, result.getValue().intValue());
                assertEquals("Affinity lost after failover on iteration " + i,
                        failoverTarget, result.getNode());
            }
        } finally {
            try {
                bean.remove();
            } catch (Exception ignored) {
            }
        }
    }

    private Incrementor lookupStatefulBean() throws Exception {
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
            return (Incrementor) ic.lookup("java:service/StatefulIncrementorBean!"
                    + Incrementor.class.getName() + "?stateful=true");
        });
    }
}
