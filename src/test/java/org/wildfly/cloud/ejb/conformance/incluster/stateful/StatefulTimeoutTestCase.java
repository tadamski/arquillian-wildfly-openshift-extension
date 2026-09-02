package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import jakarta.ejb.NoSuchEJBException;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TimeoutStatefulRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TimeoutStatefulBean;

/**
 * Tests @StatefulTimeout on a clustered SFSB. Invokes the bean twice to establish
 * state, sleeps 10 seconds to exceed the timeout, then expects NoSuchEJBException
 * on the next call — proving the container removed the timed-out instance.
 */
@RunWith(Arquillian.class)
public class StatefulTimeoutTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(TimeoutStatefulRemote.class, TimeoutStatefulBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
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
