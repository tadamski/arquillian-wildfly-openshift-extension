package org.wildfly.cloud.ejb.conformance.outsidecluster.rest;

import javax.ws.rs.client.Client;
import javax.ws.rs.client.ClientBuilder;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.RunAsClient;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Tests basic outside-cluster REST invocation via OpenShift route. Deploys a simple
 * WAR with a JAX-RS endpoint, then calls it from outside the cluster (@RunAsClient)
 * through the route URL. Expects the endpoint to return "foobar" for param "foo".
 */
@RunWith(Arquillian.class)
@RunAsClient
public class OutsideClusterInvocationTestCase {

    public static final String PRINCIPAL = "alice";
    public static final String PASSWORD = "topsecret";

    @Deployment(name = "outside")
    public static WebArchive service() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "outside.war");
        war.addClasses(TestApplication.class, TestEndpoint.class);
        return war;
    }

    @Test
    public void test() throws Exception {
        Thread.sleep(3000);
        Client client = ClientBuilder.newClient();
        String result = client.target("http://outside-route-wildfly-testsuite.apps-crc.testing/outside").queryParam("param", "foo")
                .request("text/plain").get(String.class);
        Assert.assertEquals("foobar", result);
    }
}
