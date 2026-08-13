package org.wildfly.arquillian.openshift.incluster.failover;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.Hashtable;
import java.util.concurrent.CompletableFuture;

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
import org.wildfly.arquillian.openshift.incluster.failover.bean.SlowStatefulIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.arquillian.openshift.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;

/**
 * Verifies SFSB failover with a slow bean: kills the pod while an invocation
 * is in flight and verifies that the counter state is preserved on the
 * failover node.
 */
@RunWith(Arquillian.class)
public class ConcurrentStatefulFailoverTestCase {

    private static final String PRINCIPAL = "alice";
    private static final String PASSWORD = "topsecret";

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
                StatefulIncrementorBean.class, StatelessIncrementorBean.class,
                SlowStatefulIncrementorBean.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(2)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    @Test
    @OperateOnDeployment("client")
    public void testMidInvocationFailover() throws Exception {
        Incrementor bean = lookupSlowStatefulBean();
        try {
            Result<Integer> result = bean.increment();
            String target = result.getNode();
            assertEquals(1, result.getValue().intValue());
            System.out.println("Slow SFSB initial target: " + target);

            CompletableFuture.runAsync(() -> {
                try {
                    Thread.sleep(2000);
                    System.out.println("Killing pod " + target + " mid-invocation");
                    KubernetesHelper.deletePod(Constants.OPENSHIFT_NAMESPACE, target);
                } catch (Exception e) {
                    System.err.println("Failed to kill pod: " + e);
                }
            });

            // SlowStatefulIncrementorBean.increment() sleeps 5s — pod gets killed at ~2s
            Result<Integer> midFlightResult = null;
            try {
                midFlightResult = bean.increment();
                System.out.println("Mid-flight call succeeded on node: " + midFlightResult.getNode()
                        + ", count=" + midFlightResult.getValue());
            } catch (Exception e) {
                System.out.println("Mid-flight call failed (expected): " + e.getClass().getSimpleName());
            }

            KubernetesHelper.waitForPodTermination(Constants.OPENSHIFT_NAMESPACE, target, 60_000);

            result = bean.increment();
            String failoverTarget = result.getNode();
            System.out.println("After failover: node=" + failoverTarget + ", count=" + result.getValue());

            assertNotEquals("Bean did not failover to a different node", target, failoverTarget);

            int expectedCount = result.getValue();
            for (int i = 0; i < 5; i++) {
                result = bean.increment();
                assertEquals("Counter not sequential after failover",
                        ++expectedCount, result.getValue().intValue());
                assertEquals("Affinity lost after failover", failoverTarget, result.getNode());
            }
        } finally {
            try {
                bean.remove();
            } catch (Exception ignored) {
            }
        }
    }

    private Incrementor lookupSlowStatefulBean() throws Exception {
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
            return (Incrementor) ic.lookup("java:service/SlowStatefulIncrementorBean!"
                    + Incrementor.class.getName() + "?stateful=true");
        });
    }
}
