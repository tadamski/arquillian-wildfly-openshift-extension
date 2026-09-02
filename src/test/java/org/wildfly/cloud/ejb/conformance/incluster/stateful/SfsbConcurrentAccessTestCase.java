package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.SlowStatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * EJB §4.3.13 / §4.10.13: the container must serialize concurrent calls to
 * the same stateful session bean instance.
 *
 * Uses SlowStatefulIncrementorBean (5s sleep per call) to create a window
 * where two threads overlap on the same SFSB proxy. The container must
 * serialize them — both calls must succeed and the counter must increment
 * correctly without race conditions.
 */
@RunWith(Arquillian.class)
public class SfsbConcurrentAccessTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, Result.class, SlowStatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testConcurrentCallsAreSerialized() throws Exception {
        Incrementor sfsb = lookupIncrementor("SlowStatefulIncrementorBean", true);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicReference<Result<Integer>> result1 = new AtomicReference<>();
        AtomicReference<Result<Integer>> result2 = new AtomicReference<>();
        AtomicInteger failures = new AtomicInteger();

        ExecutorService executor = Executors.newFixedThreadPool(2);

        Future<?> f1 = executor.submit(() -> {
            try {
                startGate.await();
                result1.set(sfsb.increment());
            } catch (Exception e) {
                failures.incrementAndGet();
            }
        });
        Future<?> f2 = executor.submit(() -> {
            try {
                startGate.await();
                result2.set(sfsb.increment());
            } catch (Exception e) {
                failures.incrementAndGet();
            }
        });

        startGate.countDown();
        f1.get(30, TimeUnit.SECONDS);
        f2.get(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertEquals("No thread should fail", 0, failures.get());
        assertNotNull("Thread 1 must get a result", result1.get());
        assertNotNull("Thread 2 must get a result", result2.get());

        int v1 = result1.get().getValue();
        int v2 = result2.get().getValue();
        assertTrue("Both values must be positive", v1 > 0 && v2 > 0);
        assertTrue("Values must be distinct (serialized access)",
                v1 != v2);
        assertTrue("Counter values must be 1 and 2 in some order",
                (v1 == 1 && v2 == 2) || (v1 == 2 && v2 == 1));
    }
}
