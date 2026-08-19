package org.wildfly.arquillian.openshift.suite;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Set;

import javax.naming.Context;
import javax.naming.InitialContext;

import jakarta.transaction.Status;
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
import org.wildfly.arquillian.openshift.incluster.failover.KubernetesHelper;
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
 * Non-destructive tests for the standard 2-replica cluster profile.
 * All tests share one set of pods — one deploy cycle for the entire suite.
 */
@RunWith(Arquillian.class)
public class ClusterTests {

    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(Incrementor.class, Result.class, KubernetesHelper.class);
        war.addClasses(CallerIdentity.class);
        war.addClasses(StatefulRemote.class);
        war.addAsManifestResource("wildfly-config.xml");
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
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    // ── Simple stateful stickiness ──────────────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testSimpleStatefulStickiness() throws Exception {
        StatefulRemote bean = lookupStatefulBean();
        for (int i = 0; i < 100; i++) {
            bean.invoke();
        }
    }

    // ── HTTP transport: SLSB distribution ───────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testStatelessInvocation() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);

        Set<String> nodes = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            Result<Integer> result = slsb.increment();
            assertNotNull("Result should not be null", result);
            nodes.add(result.getNode());
        }
        assertTrue("SLSB calls should distribute across pods", nodes.size() >= 2);
    }

    // ── HTTP transport: SFSB affinity ───────────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testStatefulInvocation() throws Exception {
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        try {
            String target = null;
            for (int i = 1; i <= 20; i++) {
                Result<Integer> result = sfsb.increment();
                assertEquals("Counter mismatch", i, result.getValue().intValue());
                if (target == null) {
                    target = result.getNode();
                }
                assertEquals("SFSB affinity lost on iteration " + i, target, result.getNode());
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }

    // ── Caller principal propagation ────────────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testCallerPrincipalPropagation() throws Exception {
        CallerIdentity bean = lookupCallerIdentity();

        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL).usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);
        String principal = authContext.runCallable(bean::getCallerPrincipal);

        assertNotNull("Caller principal should not be null", principal);
        assertEquals("Caller principal should be propagated", PRINCIPAL, principal);
    }

    // ── TX affinity: SLSB pinned in TX, distributes after commit ───────

    @Test
    @OperateOnDeployment("client")
    public void testTxAffinityAndRelease() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            List<String> txNodes = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                Result<Integer> result = slsb.increment();
                txNodes.add(result.getNode());
            }
            utx.commit();
            committed = true;

            Set<String> uniqueTxNodes = new HashSet<>(txNodes);
            assertEquals("Within TX, all SLSB calls must go to same pod", 1, uniqueTxNodes.size());
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }

        List<String> postTxNodes = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Result<Integer> result = slsb.increment();
            postTxNodes.add(result.getNode());
        }

        Set<String> uniquePostTxNodes = new HashSet<>(postTxNodes);
        assertTrue("After TX commit, SLSB calls should distribute", uniquePostTxNodes.size() >= 2);
    }

    // ── UserTransaction commit ──────────────────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testTxCommit() throws Exception {
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        try {
            Result<Integer> result = slsb.increment();
            assertNotNull(result);
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }
    }

    // ── UserTransaction rollback ────────────────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testTxRollback() throws Exception {
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        try {
            Result<Integer> result = slsb.increment();
            assertNotNull(result);
        } finally {
            utx.rollback();
        }
    }

    // ── Session affinity survives TX commit ──────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testSessionSurvivesTxCommit() throws Exception {
        cleanupTransaction();
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        UserTransaction utx = lookupUserTransaction();
        int expectedCount = 0;

        try {
            // Establish SFSB session before TX to set NodeAffinity on the proxy.
            // First-call-inside-TX hits an NPE in HttpStickinessHelper.addEncodedSessionID
            // because the proxy still has URIAffinity and the HAProxy hostname has no session ID.
            Result<Integer> result = sfsb.increment();
            String target = result.getNode();
            expectedCount++;
            assertEquals(expectedCount, result.getValue().intValue());

            utx.begin();
            boolean committed = false;
            try {
                for (int i = 0; i < 4; i++) {
                    result = sfsb.increment();
                    expectedCount++;
                    assertEquals(expectedCount, result.getValue().intValue());
                    assertEquals("In-TX: affinity lost", target, result.getNode());
                }
                utx.commit();
                committed = true;

                for (int i = 0; i < 5; i++) {
                    result = sfsb.increment();
                    expectedCount++;
                    assertEquals("Counter discontinuity after TX commit",
                            expectedCount, result.getValue().intValue());
                    assertEquals("Post-TX: session affinity lost after TX commit",
                            target, result.getNode());
                }
            } finally {
                if (!committed) {
                    try { utx.rollback(); } catch (Exception ignored) {}
                }
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }

    // ── TX affinity does not leak (SLSB redistributes after commit) ─────

    @Test
    @OperateOnDeployment("client")
    public void testTxAffinityDoesNotLeak() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        utx.begin();
        boolean committed = false;
        List<String> txNodes = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                Result<Integer> result = slsb.increment();
                txNodes.add(result.getNode());
            }
            utx.commit();
            committed = true;
        } finally {
            if (!committed) {
                try { utx.rollback(); } catch (Exception ignored) {}
            }
        }

        Set<String> uniqueTxNodes = new HashSet<>(txNodes);
        assertEquals("TX affinity: all SLSB calls must go to one pod", 1, uniqueTxNodes.size());

        List<String> postNodes = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Result<Integer> result = slsb.increment();
            postNodes.add(result.getNode());
        }

        Set<String> uniquePostNodes = new HashSet<>(postNodes);
        assertTrue("After TX commit, SLSB calls must distribute again", uniquePostNodes.size() >= 2);
    }

    // ── Mixed SFSB + SLSB in TX: co-location then independence ──────────

    @Test
    @OperateOnDeployment("client")
    public void testMixedBeanAffinity() throws Exception {
        cleanupTransaction();
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        try {
            Result<Integer> sfsbResult = sfsb.increment();
            String sfsbTarget = sfsbResult.getNode();

            utx.begin();
            boolean committed = false;
            try {
                List<String> slsbTxNodes = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    Result<Integer> slsbResult = slsb.increment();
                    slsbTxNodes.add(slsbResult.getNode());
                }

                Set<String> uniqueSlsbTxNodes = new HashSet<>(slsbTxNodes);
                assertEquals("SLSB calls within TX must all go to one pod",
                        1, uniqueSlsbTxNodes.size());

                utx.commit();
                committed = true;
            } finally {
                if (!committed) {
                    try { utx.rollback(); } catch (Exception ignored) {}
                }
            }

            List<String> slsbPostNodes = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                Result<Integer> slsbResult = slsb.increment();
                slsbPostNodes.add(slsbResult.getNode());
            }

            Set<String> uniqueSlsbPostNodes = new HashSet<>(slsbPostNodes);
            assertTrue("SLSB must distribute after TX commit", uniqueSlsbPostNodes.size() >= 2);

            sfsbResult = sfsb.increment();
            assertEquals("SFSB must stay pinned after TX commit", sfsbTarget, sfsbResult.getNode());
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }

    // ── Sequential TXs must be independent ──────────────────────────────

    @Test
    @OperateOnDeployment("client")
    public void testSequentialTxIndependence() throws Exception {
        cleanupTransaction();
        Incrementor slsb = lookupIncrementor("StatelessIncrementorBean", false);
        UserTransaction utx = lookupUserTransaction();

        for (int t = 0; t < 5; t++) {
            utx.begin();
            boolean committed = false;
            try {
                Result<Integer> result = slsb.increment();
                String node = result.getNode();

                for (int i = 0; i < 2; i++) {
                    result = slsb.increment();
                    assertEquals("TX " + t + ": affinity broken within TX", node, result.getNode());
                }
                utx.commit();
                committed = true;
            } finally {
                if (!committed) {
                    try { utx.rollback(); } catch (Exception ignored) {}
                }
            }

            Set<String> postTxNodes = new HashSet<>();
            for (int i = 0; i < 10; i++) {
                postTxNodes.add(slsb.increment().getNode());
            }
            assertTrue("TX " + t + ": affinity must not leak after commit", postTxNodes.size() >= 2);
        }
    }

    // ── Lookup helpers ──────────────────────────────────────────────────

    private Incrementor lookupIncrementor(String beanName, boolean stateful) throws Exception {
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

    private StatefulRemote lookupStatefulBean() throws Exception {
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

    private CallerIdentity lookupCallerIdentity() throws Exception {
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

    private UserTransaction lookupUserTransaction() throws Exception {
        return (UserTransaction) new InitialContext().lookup("java:jboss/UserTransaction");
    }

    private void cleanupTransaction() {
        try {
            UserTransaction utx = lookupUserTransaction();
            int status = utx.getStatus();
            if (status != Status.STATUS_NO_TRANSACTION) {
                utx.rollback();
            }
        } catch (Exception ignored) {}
    }
}
