package org.wildfly.cloud.ejb.conformance.outsidecluster.stateful;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.NoSuchEJBException;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TimeoutStatefulRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TimeoutStatefulBean;

/**
 * Outside-cluster: tests {@code @StatefulTimeout} through the OpenShift Route.
 * Invokes the bean twice, sleeps 10 s to exceed the timeout, then expects
 * {@link NoSuchEJBException} — the container removed the timed-out instance.
 */
@RunWith(Arquillian.class)
public class StatefulTimeoutTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(TimeoutStatefulRemote.class, TimeoutStatefulBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    public void testStatefulTimeoutRemovesBean() throws Exception {
        TimeoutStatefulRemote bean = lookupTimeoutStatefulBean();

        Result<Integer> r1 = bean.invoke();
        assertNotNull(r1);
        assertEquals(Integer.valueOf(1), r1.getValue());

        Result<Integer> r2 = bean.invoke();
        assertNotNull(r2);
        assertEquals(Integer.valueOf(2), r2.getValue());

        Thread.sleep(10_000);

        try {
            bean.invoke();
            fail("Expected NoSuchEJBException after stateful timeout");
        } catch (NoSuchEJBException expected) {
        }
    }
}
