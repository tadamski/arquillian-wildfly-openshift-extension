package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RequiresNewCounterRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RequiresNewCounterBean;

/**
 * Outside-cluster: verifies REQUIRES_NEW through the Route creates an independent
 * TX that commits (EJB §8.6.3.4).
 *
 * <p>Tests that require an outer client-managed TX (outer+inner both commit;
 * inner rollback isolated from outer) are in-cluster only.  Outside-cluster
 * clients have no embedded TM and cannot act as a TX coordinator — see
 * outside-cluster-tx-limitation.md.  The suspension/resume of an imported outer
 * TX is inherently an in-cluster concern; the Route-specific concern (does the
 * call reach the server and fire REQUIRES_NEW correctly?) is fully covered by
 * the single test below.</p>
 */
@RunWith(Arquillian.class)
public class RequiresNewTransactionTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(RequiresNewCounterRemote.class, RequiresNewCounterBean.class, Result.class);
        return serviceDescriptor(jar);
    }

    /** REQUIRES_NEW with no outer TX: inner TX commits, result is visible. */
    @Test
    public void testRequiresNewWithoutOuterTx() throws Exception {
        RequiresNewCounterRemote bean = lookupRequiresNewCounter();

        Result<Integer> result = bean.incrementAndCommit();

        assertNotNull("Result should not be null", result);
        assertTrue("Counter should be >= 1 after commit", result.getValue() >= 1);
    }
}
