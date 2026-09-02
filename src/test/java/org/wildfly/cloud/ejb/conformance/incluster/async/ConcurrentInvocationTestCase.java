package org.wildfly.cloud.ejb.conformance.incluster.async;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Tests EJB-over-HTTP under concurrent multi-threaded load. Validates that
 * the HTTP transport, HAProxy, and WildFly EJB container handle parallel
 * requests without errors, deadlocks, or data corruption.
 */
@RunWith(Arquillian.class)
public class ConcurrentInvocationTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, StatefulIncrementorBean.class, IncrementorBean.class, StatelessIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    private static final int THREADS = 10;
    private static final int CALLS_PER_THREAD = 20;

    @Test
    @OperateOnDeployment("client")
    public void testConcurrentStatelessCalls() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        CountDownLatch startGate = new CountDownLatch(1);
        CopyOnWriteArrayList<String> allNodes = new CopyOnWriteArrayList<>();
        AtomicInteger failures = new AtomicInteger();

        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < THREADS; t++) {
            futures.add(executor.submit(() -> {
                try {
                    startGate.await();
                    for (int i = 0; i < CALLS_PER_THREAD; i++) {
                        Result<Integer> result = bean.increment();
                        allNodes.add(result.getNode());
                    }
                } catch (Exception e) {
                    System.out.println("Thread failed: " + e.getMessage());
                    failures.incrementAndGet();
                }
            }));
        }

        startGate.countDown();

        for (Future<?> f : futures) {
            f.get(120, TimeUnit.SECONDS);
        }
        executor.shutdown();

        assertEquals("No thread should fail", 0, failures.get());
        assertEquals("Total calls should match",
                THREADS * CALLS_PER_THREAD, allNodes.size());

        Set<String> uniqueNodes = new HashSet<>(allNodes);
        System.out.println("Concurrent SLSB nodes: " + uniqueNodes
                + " (" + allNodes.size() + " total calls)");
        assertTrue("Both pods should handle concurrent requests",
                uniqueNodes.size() >= 2);
    }

    @Test
    @OperateOnDeployment("client")
    public void testConcurrentStatefulSessions() throws Exception {
        int sessionCount = 5;
        List<Incrementor> beans = new ArrayList<>();
        for (int i = 0; i < sessionCount; i++) {
            beans.add(lookupIncrementor("StatefulIncrementorBean", true));
        }

        ExecutorService executor = Executors.newFixedThreadPool(sessionCount);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();

        List<Future<List<Integer>>> futures = new ArrayList<>();
        for (int s = 0; s < sessionCount; s++) {
            final Incrementor bean = beans.get(s);
            futures.add(executor.submit(() -> {
                List<Integer> values = new ArrayList<>();
                try {
                    startGate.await();
                    for (int i = 0; i < CALLS_PER_THREAD; i++) {
                        Result<Integer> result = bean.increment();
                        values.add(result.getValue());
                    }
                } catch (Exception e) {
                    System.out.println("Session failed: " + e.getMessage());
                    failures.incrementAndGet();
                }
                return values;
            }));
        }

        startGate.countDown();

        for (Future<List<Integer>> f : futures) {
            List<Integer> values = f.get(120, TimeUnit.SECONDS);
            if (!values.isEmpty()) {
                for (int i = 1; i < values.size(); i++) {
                    assertTrue("Counter should be strictly increasing within a session",
                            values.get(i) > values.get(i - 1));
                }
                assertEquals("Each session should have sequential values",
                        CALLS_PER_THREAD, values.size());
            }
        }
        executor.shutdown();

        assertEquals("No session should fail", 0, failures.get());
        System.out.println(sessionCount + " concurrent SFSB sessions OK, "
                + CALLS_PER_THREAD + " calls each");
    }
}
