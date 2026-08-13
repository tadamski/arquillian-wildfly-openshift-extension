package org.wildfly.arquillian.openshift.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Set;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NamingException;

import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;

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

@RunWith(Arquillian.class)
public class StatelessFailoverTestCase {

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
        Incrementor bean = lookupStatelessBean();

        List<String> nodes = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodes.add(result.getNode());
            Thread.sleep(10);
        }

        Set<String> uniqueNodes = new HashSet<>(nodes);
        System.out.println("SLSB load distribution: " + nodes);
        assertTrue("Expected calls distributed across both pods, got: " + uniqueNodes,
                uniqueNodes.size() >= 2);

        String podToKill = nodes.get(0);
        String survivor = nodes.stream().filter(n -> !n.equals(podToKill)).findFirst()
                .orElseThrow(() -> new AssertionError("All calls went to same pod"));

        System.out.println("Deleting pod " + podToKill + ", expecting survivor " + survivor);
        KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, podToKill);
        KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, podToKill, 60_000);

        List<String> nodesAfterFailover = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            nodesAfterFailover.add(result.getNode());
        }

        System.out.println("SLSB after failover: " + nodesAfterFailover);
        assertEquals("All calls should go to survivor after failover",
                COUNT, Collections.frequency(nodesAfterFailover, survivor));
    }

    private Incrementor lookupStatelessBean() throws Exception {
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
            return (Incrementor) ic.lookup("java:service/StatelessIncrementorBean!"
                    + Incrementor.class.getName());
        });
    }
}
