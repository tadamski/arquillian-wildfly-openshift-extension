package org.wildfly.arquillian.openshift.incluster.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Hashtable;
import java.util.Set;

import javax.naming.Context;
import javax.naming.InitialContext;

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

/**
 * Verifies basic SLSB and SFSB lookup and invocation over HTTP through HAProxy.
 */
@RunWith(Arquillian.class)
public class HttpEjbInvocationTestCase {

    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(Incrementor.class, Result.class);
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
    public void testStatelessInvocation() throws Exception {
        Incrementor slsb = lookupBean("StatelessIncrementorBean", false);

        Set<String> nodes = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            Result<Integer> result = slsb.increment();
            assertNotNull("Result should not be null", result);
            assertNotNull("Node name should not be null", result.getNode());
            nodes.add(result.getNode());
        }

        System.out.println("SLSB nodes: " + nodes);
        assertTrue("SLSB calls should distribute across pods", nodes.size() >= 2);
    }

    @Test
    @OperateOnDeployment("client")
    public void testStatefulInvocation() throws Exception {
        Incrementor sfsb = lookupBean("StatefulIncrementorBean", true);
        try {
            String target = null;
            for (int i = 1; i <= 20; i++) {
                Result<Integer> result = sfsb.increment();
                assertEquals("Counter mismatch", i, result.getValue().intValue());
                if (target == null) {
                    target = result.getNode();
                    System.out.println("SFSB target: " + target);
                }
                assertEquals("SFSB affinity lost on iteration " + i, target, result.getNode());
            }
        } finally {
            try {
                sfsb.remove();
            } catch (Exception ignored) {
            }
        }
    }

    private Incrementor lookupBean(String beanName, boolean stateful) throws Exception {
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
}
