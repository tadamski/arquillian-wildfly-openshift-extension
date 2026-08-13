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
 * SFSB + SLSB in the same TX: within TX, both must go to the SFSB's node
 * (TX affinity co-locates with session). After TX commit, SLSB distributes
 * but SFSB stays pinned.
 */
@RunWith(Arquillian.class)
public class MixedBeanTxAffinityTestCase {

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
    public void testMixedBeanAffinity() throws Exception {
        Incrementor sfsb = lookupBean("StatefulIncrementorBean", true);
        Incrementor slsb = lookupBean("StatelessIncrementorBean", false);
        UserTransaction utx = (UserTransaction) new InitialContext().lookup("java:jboss/UserTransaction");

        try {
            // Establish session — pin SFSB to a node
            Result<Integer> sfsbResult = sfsb.increment();
            String sfsbTarget = sfsbResult.getNode();
            System.out.println("SFSB pinned to: " + sfsbTarget);

            // Begin TX — call SFSB then SLSB
            utx.begin();
            try {
                sfsbResult = sfsb.increment();
                assertEquals("SFSB must stay on session node in TX", sfsbTarget, sfsbResult.getNode());

                List<String> slsbTxNodes = new ArrayList<>();
                for (int i = 0; i < COUNT; i++) {
                    Result<Integer> slsbResult = slsb.increment();
                    slsbTxNodes.add(slsbResult.getNode());
                }

                Set<String> uniqueSlsbTxNodes = new HashSet<>(slsbTxNodes);
                System.out.println("SLSB in TX nodes: " + uniqueSlsbTxNodes);
                assertEquals("SLSB in TX must be co-located with SFSB",
                        1, uniqueSlsbTxNodes.size());
                assertEquals("SLSB in TX must go to SFSB's node",
                        sfsbTarget, slsbTxNodes.get(0));

                utx.commit();
            } catch (Exception e) {
                try { utx.rollback(); } catch (Exception ignored) {}
                throw e;
            }

            // Post TX: SLSB distributes, SFSB stays
            List<String> slsbPostNodes = new ArrayList<>();
            for (int i = 0; i < COUNT; i++) {
                Result<Integer> slsbResult = slsb.increment();
                slsbPostNodes.add(slsbResult.getNode());
            }

            Set<String> uniqueSlsbPostNodes = new HashSet<>(slsbPostNodes);
            System.out.println("SLSB post-TX nodes: " + uniqueSlsbPostNodes);
            assertTrue("SLSB must distribute after TX commit, got: " + uniqueSlsbPostNodes,
                    uniqueSlsbPostNodes.size() >= 2);

            sfsbResult = sfsb.increment();
            assertEquals("SFSB must stay pinned after TX commit", sfsbTarget, sfsbResult.getNode());
            System.out.println("SFSB still on: " + sfsbResult.getNode() + " (correct)");
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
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
