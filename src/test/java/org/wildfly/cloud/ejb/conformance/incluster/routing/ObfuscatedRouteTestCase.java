package org.wildfly.cloud.ejb.conformance.incluster.routing;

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

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.Constants;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.wildfly.security.auth.client.AuthenticationConfiguration;
import org.wildfly.security.auth.client.AuthenticationContext;
import org.wildfly.security.auth.client.MatchRule;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests EJB invocation through direct pod DNS names, bypassing HAProxy.
 * Verifies the WildFly HTTP EJB endpoint handles routing correctly when
 * clients connect directly to individual pods via their StatefulSet DNS
 * names (service-N.service-headless.ns.svc.cluster.local).
 */
@RunWith(Arquillian.class)
public class ObfuscatedRouteTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, StatefulIncrementorBean.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    private static final int COUNT = 20;

    private static String directPodUrl(int podIndex) {
        return String.format(
                "http://service-%d.service-headless.%s.svc.cluster.local:8080/wildfly-services",
                podIndex, Constants.OPENSHIFT_NAMESPACE);
    }

    private Incrementor lookupViaDirectPod(int podIndex, String beanName, boolean stateful)
            throws Exception {
        AuthenticationConfiguration authConfig = AuthenticationConfiguration.empty()
                .useName(PRINCIPAL).usePassword(PASSWORD);
        AuthenticationContext authContext = AuthenticationContext.empty()
                .with(MatchRule.ALL, authConfig);

        String url = directPodUrl(podIndex);
        return authContext.runCallable(() -> {
            Hashtable<String, String> table = new Hashtable<>();
            table.put(Context.INITIAL_CONTEXT_FACTORY,
                    "org.wildfly.naming.client.WildFlyInitialContextFactory");
            table.put(Context.PROVIDER_URL, url);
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

    @Test
    @OperateOnDeployment("client")
    public void testDirectPodInvocation() throws Exception {
        for (int pod = 0; pod < 2; pod++) {
            Incrementor bean = lookupViaDirectPod(pod, "StatelessIncrementorBean", false);

            List<String> nodes = new ArrayList<>();
            for (int i = 0; i < COUNT; i++) {
                Result<Integer> result = bean.increment();
                assertNotNull("Result should not be null for pod " + pod, result);
                nodes.add(result.getNode());
            }

            System.out.println("Direct pod " + pod + " → nodes: " + new HashSet<>(nodes));
            assertTrue("Direct connection to pod " + pod + " should reach service-" + pod,
                    nodes.contains("service-" + pod));
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testStatefulAffinityThroughDirectConnection() throws Exception {
        Incrementor bean = lookupViaDirectPod(0, "StatefulIncrementorBean", true);

        Set<String> nodes = new HashSet<>();
        int prev = 0;
        for (int i = 0; i < COUNT; i++) {
            Result<Integer> result = bean.increment();
            assertNotNull(result);
            assertTrue("Counter should be sequential", result.getValue() > prev);
            prev = result.getValue();
            nodes.add(result.getNode());
        }

        System.out.println("Stateful via direct connection → nodes: " + nodes);
        assertEquals("All stateful calls should stick to one pod", 1, nodes.size());
        assertEquals("Should stick to pod 0", "service-0", nodes.iterator().next());
    }

    @Test
    @OperateOnDeployment("client")
    public void testBothPodsIndependentlyFunctional() throws Exception {
        for (int pod = 0; pod < 2; pod++) {
            Incrementor bean = lookupViaDirectPod(pod, "StatelessIncrementorBean", false);
            Result<Integer> result = bean.increment();
            assertNotNull("Pod " + pod + " should respond", result);
            assertEquals("Should hit the targeted pod",
                    "service-" + pod, result.getNode());
        }
    }
}
