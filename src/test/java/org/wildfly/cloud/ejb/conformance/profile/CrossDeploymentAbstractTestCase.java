package org.wildfly.cloud.ejb.conformance.profile;

import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.BackendEchoBean;
import org.wildfly.cloud.ejb.conformance.incluster.bean.BackendEchoRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounter;
import org.wildfly.cloud.ejb.conformance.incluster.bean.MandatoryCounterBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.IncrementorBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.StatelessIncrementorBean;

/**
 * Extended profile for cross-deployment tests. Adds a third deployment — backend JAR
 * (1 replica) — to the InClusterEjb profile. Provides lookup helpers for backend beans
 * via the backend-proxy route. Used by CrossDeploymentLookup and CrossServiceTransaction.
 */
@RunWith(Arquillian.class)
public abstract class CrossDeploymentAbstractTestCase extends InClusterEjbAbstractTestCase {

    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(Incrementor.class, IncrementorBean.class, StatelessIncrementorBean.class, Result.class);
        jar.addClasses(MandatoryCounter.class, MandatoryCounterBean.class);
        return serviceDescriptor(jar);
    }

    @Deployment(name = "backend")
    public static WildFlyServerDescriptor backend() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "backend.jar");
        jar.addClasses(BackendEchoRemote.class, BackendEchoBean.class, Result.class);
        jar.addClasses(MandatoryCounter.class, MandatoryCounterBean.class);
        return new WildFlyServerDescriptor(jar)
                .setReplicas(1)
                .setPrincipal(PRINCIPAL)
                .setPassword(PASSWORD);
    }

    protected BackendEchoRemote lookupBackendEcho() throws Exception {
        return (BackendEchoRemote) createInitialContext("backend").lookup("java:backend/BackendEchoBean!"
                + BackendEchoRemote.class.getName());
    }

    protected MandatoryCounter lookupBackendMandatoryCounter() throws Exception {
        return (MandatoryCounter) createInitialContext("backend").lookup("java:backend/MandatoryCounterBean!"
                + MandatoryCounter.class.getName());
    }
}
