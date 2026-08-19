package org.wildfly.arquillian.openshift.cluster;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.incluster.stateful.StatefulRemote;
import org.wildfly.arquillian.openshift.profile.InClusterEjbAbstractTestCase;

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
