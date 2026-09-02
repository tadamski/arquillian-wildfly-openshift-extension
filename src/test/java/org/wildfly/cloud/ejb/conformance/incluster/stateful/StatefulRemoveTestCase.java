package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RemovableRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RemovableBean;

/**
 * Tests @Remove method handling for SFSBs over HTTP. Calls invoke() 3 times to
 * build state, then calls finish() (@Remove). Any subsequent invoke() must throw
 * an exception since the bean instance has been destroyed.
 */
@RunWith(Arquillian.class)
public class StatefulRemoveTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(RemovableRemote.class, RemovableBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testRemoveDestroysBean() throws Exception {
        RemovableRemote bean = lookupRemovableBean();

        for (int i = 1; i <= 3; i++) {
            Result<Integer> result = bean.invoke();
            assertNotNull(result);
            assertEquals(Integer.valueOf(i), result.getValue());
        }

        Result<Integer> finalResult = bean.finish();
        assertNotNull(finalResult);
        assertEquals(Integer.valueOf(3), finalResult.getValue());

        boolean threw = false;
        try {
            bean.invoke();
        } catch (Exception expected) {
            threw = true;
        }
        assertTrue("Bean should not be usable after @Remove", threw);
    }
}
