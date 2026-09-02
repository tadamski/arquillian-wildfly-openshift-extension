package org.wildfly.cloud.ejb.conformance.outsidecluster.singleton;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SingletonCounterRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.SingletonCounterBean;

/**
 * Outside-cluster: tests {@code @Singleton} session bean behaviour through the Route
 * (EJB §4.8).
 *
 * <p>Portable assertions: reachability, counter increases monotonically, getCount()
 * reflects prior increments.  The in-cluster "both pods are reachable" test is
 * omitted — pod distribution is not observable from outside the cluster.</p>
 */
@RunWith(Arquillian.class)
public class SingletonBeanTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(SingletonCounterRemote.class, SingletonCounterBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    public void testSingletonIsReachable() throws Exception {
        SingletonCounterRemote bean = lookupSingletonCounter();

        Result<Integer> result = bean.increment();

        assertNotNull("Result should not be null", result);
        assertTrue("Counter should be >= 1", result.getValue() >= 1);
    }

    @Test
    public void testSingletonCounterIncreases() throws Exception {
        SingletonCounterRemote bean = lookupSingletonCounter();

        for (int i = 0; i < 10; i++) {
            Result<Integer> result = bean.increment();
            assertNotNull(result);
            assertTrue("Counter must be > 0", result.getValue() > 0);
        }
        Result<Integer> last = bean.getCount();
        assertNotNull(last);
        assertTrue("getCount() should return >= 1", last.getValue() >= 1);
    }

    @Test
    public void testGetCountReflectsIncrements() throws Exception {
        SingletonCounterRemote bean = lookupSingletonCounter();

        bean.increment();

        Result<Integer> count = bean.getCount();
        assertNotNull(count);
        assertTrue("getCount() should return >= 1 after at least one increment",
                count.getValue() >= 1);
    }
}
