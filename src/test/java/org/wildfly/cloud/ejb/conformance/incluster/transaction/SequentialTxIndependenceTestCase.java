package org.wildfly.cloud.ejb.conformance.incluster.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;

import jakarta.transaction.UserTransaction;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests that sequential transactions are independent — each TX pins SLSB calls
 * to one pod, but after commit the affinity releases. Runs 5 TX cycles, verifying
 * within-TX affinity and post-commit distribution each time.
 */
@RunWith(Arquillian.class)
public class SequentialTxIndependenceTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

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
}
