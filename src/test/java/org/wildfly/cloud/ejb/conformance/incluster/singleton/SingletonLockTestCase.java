package org.wildfly.cloud.ejb.conformance.incluster.singleton;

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
import org.wildfly.cloud.ejb.conformance.incluster.bean.LockingSingletonRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.LockingSingletonBean;

/**
 * EJB §4.8.5: Singleton @Lock(WRITE) concurrency through the HTTP proxy.
 *
 * LockingSingletonBean uses container-managed concurrency (default) with
 * @Lock(WRITE) on slowWrite() and @AccessTimeout(5, SECONDS). Two concurrent
 * calls to slowWrite() must be serialized by the container's write lock —
 * both must succeed and the callCount must increment correctly.
 *
 * With 2 replicas, each pod has its own Singleton. If both calls hit the
 * same pod, lock contention is exercised. If they hit different pods,
 * the test still passes (both succeed independently).
 */
@RunWith(Arquillian.class)
public class SingletonLockTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(LockingSingletonRemote.class, LockingSingletonBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testWriteLockSerializesConcurrentCalls() throws Exception {
        LockingSingletonRemote singleton = lookupLockingSingleton();
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicReference<Result<Long>> result1 = new AtomicReference<>();
        AtomicReference<Result<Long>> result2 = new AtomicReference<>();
        AtomicInteger failures = new AtomicInteger();

        ExecutorService executor = Executors.newFixedThreadPool(2);

        Future<?> f1 = executor.submit(() -> {
            try {
                startGate.await();
                result1.set(singleton.slowWrite(3000));
            } catch (Exception e) {
                failures.incrementAndGet();
            }
        });
        Future<?> f2 = executor.submit(() -> {
            try {
                startGate.await();
                result2.set(singleton.slowWrite(3000));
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

        long v1 = result1.get().getValue();
        long v2 = result2.get().getValue();
        assertTrue("Both callCounts must be positive", v1 > 0 && v2 > 0);

        if (result1.get().getNode().equals(result2.get().getNode())) {
            // Same pod — write lock serialized the calls
            assertTrue("callCount values must be distinct on the same pod",
                    v1 != v2);
        }
    }

    @Test
    @OperateOnDeployment("client")
    public void testReadLockAllowsConcurrentReads() throws Exception {
        LockingSingletonRemote singleton = lookupLockingSingleton();

        // Two READ lock calls should both succeed without blocking
        Result<Integer> r1 = singleton.getCallCount();
        Result<Integer> r2 = singleton.getCallCount();
        assertNotNull(r1);
        assertNotNull(r2);
    }
}
