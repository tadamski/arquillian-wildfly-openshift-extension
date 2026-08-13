package org.wildfly.arquillian.openshift.incluster.transaction.affinity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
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
 * Within a UserTransaction, all SLSB calls must go to the same pod (TX affinity).
 * After commit, calls must distribute again (TX affinity must not leak).
 */
@RunWith(Arquillian.class)
public class TransactionAffinityStatelessTestCase {

    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";
    private static final int COUNT = 20;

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
    public void testTxAffinityAndRelease() throws Exception {
        Incrementor slsb = lookupStatelessBean();
        UserTransaction utx = (UserTransaction) new InitialContext().lookup("java:jboss/UserTransaction");

        // Phase 1: within TX, all calls pinned to one pod
        utx.begin();
        try {
            List<String> txNodes = new ArrayList<>();
            for (int i = 0; i < COUNT; i++) {
                Result<Integer> result = slsb.increment();
                txNodes.add(result.getNode());
            }
            utx.commit();

            Set<String> uniqueTxNodes = new HashSet<>(txNodes);
            System.out.println("TX nodes: " + txNodes);
            assertEquals("Within TX, all SLSB calls must go to same pod", 1, uniqueTxNodes.size());
        } catch (Exception e) {
            try { utx.rollback(); } catch (Exception ignored) {}
            throw e;
        }

        // Phase 2: after commit, calls distribute again
        List<String> postTxNodes = new ArrayList<>();
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = slsb.increment();
            postTxNodes.add(result.getNode());
        }

        Set<String> uniquePostTxNodes = new HashSet<>(postTxNodes);
        System.out.println("Post-TX nodes: " + postTxNodes);
        assertTrue("After TX commit, SLSB calls should distribute across pods, got: " + uniquePostTxNodes,
                uniquePostTxNodes.size() >= 2);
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
