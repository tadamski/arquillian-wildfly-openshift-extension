package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.PassivationRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.InClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.PassivationBean;

/**
 * Tests SFSB passivation/activation lifecycle with max-active-beans=5. Creates 13
 * SFSB instances to exceed the limit, then checks that the original bean was
 * passivated and subsequently activated when accessed again. Expects both
 * wasPassivated() and wasActivated() to return true.
 */
@RunWith(Arquillian.class)
public class StatefulPassivationTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(PassivationRemote.class, PassivationBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    @OperateOnDeployment("client")
    public void testPassivationAndActivation() throws Exception {
        List<PassivationRemote> overflow = new ArrayList<>();
        try {
            PassivationRemote target = lookupPassivationBean();
            Result<Integer> initial = target.invoke();
            assertNotNull("Initial invoke should return a result", initial);

            for (int i = 0; i < 12; i++) {
                PassivationRemote extra = lookupPassivationBean();
                extra.invoke();
                overflow.add(extra);
            }

            Thread.sleep(2000);

            Result<Boolean> passivated = target.wasPassivated();
            assertNotNull("wasPassivated result should not be null", passivated);
            assertTrue("Bean should have been passivated", passivated.getValue());

            Result<Boolean> activated = target.wasActivated();
            assertNotNull("wasActivated result should not be null", activated);
            assertTrue("Bean should have been activated after passivation", activated.getValue());
        } finally {
            for (PassivationRemote bean : overflow) {
                try { bean.remove(); } catch (Exception ignored) {}
            }
        }
    }
}
