package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertEquals;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatefulIncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;

/**
 * Outside-cluster: verifies SFSB session state persists across successive calls
 * through the OpenShift Route.
 *
 * <p>The in-cluster version wraps calls in a client UserTransaction to confirm
 * counter continuity across a TX commit.  Outside-cluster clients have no
 * embedded TM; a client TX causes Infinispan SFSB lock contention across pods
 * (see outside-cluster-tx-limitation.md).  Instead, counter monotonicity across
 * multiple Route hops is asserted directly — this validates Route affinity (the
 * external HAProxy preserves session stickiness) AND that the SFSB state is not
 * corrupted between calls.</p>
 */
@RunWith(Arquillian.class)
public class SessionSurvivesTxCommitTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, Result.class, IncrementorBean.class, StatefulIncrementorBean.class);
        return serviceDescriptor(jar);
    }

    @Test
    public void testSessionSurvivesTxCommit() throws Exception {
        Incrementor sfsb = lookupIncrementor("StatefulIncrementorBean", true);

        try {
            for (int i = 1; i <= 10; i++) {
                Result<Integer> result = sfsb.increment();
                assertEquals("Counter discontinuity at call " + i + " through the Route",
                        i, result.getValue().intValue());
            }
        } finally {
            try { sfsb.remove(); } catch (Exception ignored) {}
        }
    }
}
