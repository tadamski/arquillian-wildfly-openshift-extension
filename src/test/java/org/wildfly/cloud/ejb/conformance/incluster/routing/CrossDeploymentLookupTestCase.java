package org.wildfly.cloud.ejb.conformance.incluster.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.BackendEchoRemote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.profile.CrossDeploymentAbstractTestCase;

/**
 * Tests EJB lookup across two separate WildFly deployments (service and backend).
 * Uses the CrossDeployment profile which provisions separate WildFly CRs for each
 * deployment. Verifies that beans in both deployments can be located via JNDI and
 * invoked independently, and that both deployments coexist without interference.
 */
@RunWith(Arquillian.class)
public class CrossDeploymentLookupTestCase extends CrossDeploymentAbstractTestCase {

    @Test
    @OperateOnDeployment("client")
    public void testLookupInServiceDeployment() throws Exception {
        Incrementor bean = lookupIncrementor("StatelessIncrementorBean", false);
        Result<Integer> result = bean.increment();
        assertNotNull("Result should not be null", result);
        assertNotNull("Node should not be null", result.getNode());
    }

    @Test
    @OperateOnDeployment("client")
    public void testLookupInBackendDeployment() throws Exception {
        BackendEchoRemote backend = lookupBackendEcho();
        Result<String> result = backend.echo("hello");
        assertNotNull("Result should not be null", result);
        assertEquals("backend:hello", result.getValue());
        assertNotNull("Node should not be null", result.getNode());
    }

    @Test
    @OperateOnDeployment("client")
    public void testBothDeploymentsCoexist() throws Exception {
        Incrementor service = lookupIncrementor("StatelessIncrementorBean", false);
        BackendEchoRemote backend = lookupBackendEcho();

        Result<Integer> serviceResult = service.increment();
        Result<String> backendResult = backend.echo("coexist");

        assertNotNull("Service result should not be null", serviceResult);
        assertNotNull("Service node should not be null", serviceResult.getNode());
        assertNotNull("Backend result should not be null", backendResult);
        assertEquals("backend:coexist", backendResult.getValue());
        assertNotNull("Backend node should not be null", backendResult.getNode());
    }
}
