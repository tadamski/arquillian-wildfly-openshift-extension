package org.wildfly.arquillian.openshift.incluster.transaction.affinity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Hashtable;
import java.util.Set;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.transaction.UserTransaction;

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
 * Two consecutive transactions must be independent: TX2 is free to pick a
 * different node than TX1. This proves TX affinity doesn't leak between
 * sequential transactions.
 */
@RunWith(Arquillian.class)
public class SequentialTxAffinityTestCase {

    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";
    private static final int ITERATIONS = 20;

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(Incrementor.class, Result.class);
        war.addAsManifestResource("wildfly-config.xml");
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
    public void testSequentialTxIndependence() throws Exception {
        Incrementor slsb = lookupStatelessBean();
        UserTransaction utx = (UserTransaction) new InitialContext().lookup("java:jboss/UserTransaction");

        Set<String> txTargets = new HashSet<>();

        for (int t = 0; t < ITERATIONS; t++) {
            utx.begin();
            try {
                Result<Integer> result = slsb.increment();
                String node = result.getNode();
                txTargets.add(node);

                // Within this TX, all calls must go to same node
                for (int i = 0; i < 5; i++) {
                    result = slsb.increment();
                    assertEquals("TX " + t + ": affinity broken within TX", node, result.getNode());
                }
                utx.commit();
            } catch (Exception e) {
                try { utx.rollback(); } catch (Exception ignored) {}
                throw e;
            }
        }

        System.out.println("Sequential TX targets across " + ITERATIONS + " transactions: " + txTargets);
        assertTrue("Across " + ITERATIONS + " sequential TXs, at least 2 different nodes should be chosen. "
                        + "Got: " + txTargets,
                txTargets.size() >= 2);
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
