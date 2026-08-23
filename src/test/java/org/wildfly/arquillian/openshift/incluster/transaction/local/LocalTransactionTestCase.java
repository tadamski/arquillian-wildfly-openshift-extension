package org.wildfly.arquillian.openshift.incluster.transaction.local;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.container.test.api.OperateOnDeployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.arquillian.openshift.api.WildFlyServerDescriptor;

import jakarta.naming.InitialContext;
import jakarta.naming.NamingException;

/**
 * Tests CMT MANDATORY transaction propagation over EJB-over-HTTP with a PostgreSQL
 * datasource. Uses its own profile with a "pgservice" deployment that includes
 * the postgresql-default-datasource Galleon layer. The client calls
 * performFooTransaction() which persists data in a TX, then verifies the count.
 */
@RunWith(Arquillian.class)
public class LocalTransactionTestCase {

    public static final String PRINCIPAL = "alice";
    public static final String PASSWORD = "topsecret";

    @Deployment(name = "client")
    public static WebArchive client() {
        WebArchive war = ShrinkWrap.create(WebArchive.class, "client.war");
        war.addClasses(Client.class, ClientBean.class, ServiceRemote.class);
        war.addAsManifestResource("wildfly-config.xml");
        return war;
    }

    @Deployment(name = "pgservice")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "pgservice.jar");
        jar.addClasses(ServiceRemote.class, ServiceBean.class, Foo.class);
        jar.addAsManifestResource("persistence.xml");
        return new WildFlyServerDescriptor(jar).addLayers("postgresql-default-datasource").setReplicas(2)
                .setPrincipal(PRINCIPAL).setPassword(PASSWORD)
                .addSystemProperty("POSTGRESQL_USER", "postgres")
                .addSystemProperty("POSTGRESQL_PASSWORD", "postgres")
                .addSystemProperty("POSTGRESQL_DATABASE", "postgres")
                .addSystemProperty("POSTGRESQL_HOST", "postgres.wildfly-testsuite.svc.cluster.local");
    }

    @Test
    @OperateOnDeployment("client")
    public void test() throws Exception {
        Client client = findClientBean();
        String fooName = "foo";
        client.performFooTransaction(fooName);
        client.checkBarCount(fooName, 30);
    }

    private Client findClientBean() throws NamingException {
        return (Client) new InitialContext().lookup("java:global/client/ClientBean");
    }
}
