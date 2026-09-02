package org.wildfly.cloud.ejb.conformance.outsidecluster.transaction;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import org.jboss.arquillian.junit.Arquillian;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AppExceptionThrowerRemote;
import org.wildfly.cloud.ejb.conformance.incluster.bean.RollbackAppException;
import org.wildfly.cloud.ejb.conformance.incluster.bean.TestAppException;
import org.wildfly.cloud.ejb.conformance.profile.OutsideClusterEjbAbstractTestCase;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.wildfly.cloud.ejb.arquillian.api.WildFlyServerDescriptor;
import org.wildfly.cloud.ejb.conformance.incluster.bean.AppExceptionThrowerBean;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Outside-cluster: verifies @ApplicationException exception types are preserved
 * through the OpenShift Route's HTTP transport (EJB spec §9.2.1).
 *
 * An outside-cluster client has no local TM, so TX-coordinator behaviour
 * (commit/rollback semantics) cannot be asserted here — that is covered by
 * the in-cluster AppExceptionRollbackTestCase which runs with a full client-side
 * Narayana TM inside WildFly.
 *
 * What IS distinct about the Route path: the exception must survive HTTP
 * serialisation through the external HAProxy without being wrapped into a
 * generic EJBException. These tests assert exactly that.
 */
@RunWith(Arquillian.class)
public class AppExceptionRollbackTestCase extends OutsideClusterEjbAbstractTestCase {
    @Deployment(name = "service")
    public static WildFlyServerDescriptor service() {
        JavaArchive jar = ShrinkWrap.create(JavaArchive.class, "service.jar");
        jar.addClasses(AppExceptionThrowerRemote.class, AppExceptionThrowerBean.class,
                RollbackAppException.class, TestAppException.class, Result.class);
        return serviceDescriptor(jar);
    }

    @Test
    public void testRollbackAppExceptionPropagatesToClient() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        try {
            bean.throwRollbackAppException();
            fail("Expected RollbackAppException");
        } catch (RollbackAppException e) {
            // Exception type preserved through Route — server CMT TX is rolled back by the container.
            assertNotNull(e.getMessage());
        }
    }

    @Test
    public void testDefaultAppExceptionPropagatesToClient() throws Exception {
        AppExceptionThrowerRemote bean = lookupAppExceptionThrower();
        try {
            bean.throwDefaultAppException();
            fail("Expected TestAppException");
        } catch (TestAppException e) {
            // Exception type preserved through Route — container does NOT doom the server CMT TX.
            assertNotNull(e.getMessage());
        }
    }
}
