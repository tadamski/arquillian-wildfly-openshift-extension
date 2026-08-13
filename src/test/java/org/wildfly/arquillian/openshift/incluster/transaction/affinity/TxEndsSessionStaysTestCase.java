package org.wildfly.arquillian.openshift.incluster.transaction.affinity;

import static org.junit.Assert.assertEquals;

import java.util.Hashtable;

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
 * TX commit must not break SFSB session affinity.
 * Flow: call SFSB -> begin TX -> call SFSB -> commit TX -> call SFSB
 * All calls must go to the same pod with a continuous counter.
 */
@RunWith(Arquillian.class)
public class TxEndsSessionStaysTestCase {

    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";
    private static final int COUNT = 5;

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
    public void testSessionSurvivesTxCommit() throws Exception {
        Incrementor sfsb = lookupStatefulBean();
        UserTransaction utx = (UserTransaction) new InitialContext().lookup("java:jboss/UserTransaction");
        int expectedCount = 0;

        try {
            // Phase 1: pre-TX calls establish session affinity
            Result<Integer> result = sfsb.increment();
            String target = result.getNode();
            expectedCount++;
            assertEquals(expectedCount, result.getValue().intValue());
            System.out.println("Session target: " + target);

            for (int i = 0; i < COUNT; i++) {
                result = sfsb.increment();
                expectedCount++;
                assertEquals(expectedCount, result.getValue().intValue());
                assertEquals("Pre-TX: affinity lost", target, result.getNode());
            }

            // Phase 2: within TX
            utx.begin();
            try {
                for (int i = 0; i < COUNT; i++) {
                    result = sfsb.increment();
                    expectedCount++;
                    assertEquals(expectedCount, result.getValue().intValue());
                    assertEquals("In-TX: affinity lost", target, result.getNode());
                }
                utx.commit();
            } catch (Exception e) {
                try { utx.rollback(); } catch (Exception ignored) {}
                throw e;
            }

            // Phase 3: post-TX — session affinity must survive
            for (int i = 0; i < COUNT; i++) {
                result = sfsb.increment();
                expectedCount++;
                assertEquals("Counter discontinuity after TX commit",
                        expectedCount, result.getValue().intValue());
                assertEquals("Post-TX: session affinity lost after TX commit",
                        target, result.getNode());
            }

            System.out.println("Session survived TX commit. Final count: " + expectedCount
                    + ", still on: " + target);
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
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
