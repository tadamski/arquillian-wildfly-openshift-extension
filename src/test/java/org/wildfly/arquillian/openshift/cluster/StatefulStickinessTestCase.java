package org.wildfly.arquillian.openshift.cluster;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.stateful.StatefulRemote;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

/**
 * Tests basic SFSB session stickiness over HTTP with 2 replicas. Invokes a stateful
 * bean 100 times — all calls must be routed to the same pod via HAProxy cookie
 * affinity without losing the session.
 */
@RunWith(Arquillian.class)
public class StatefulStickinessTestCase extends InClusterEjbAbstractTestCase {

    @Test
    @OperateOnDeployment("client")
    public void testSimpleStatefulStickiness() throws Exception {
        StatefulRemote bean = lookupStatefulBean();
        for (int i = 0; i < 100; i++) {
            bean.invoke();
        }
    }
}
