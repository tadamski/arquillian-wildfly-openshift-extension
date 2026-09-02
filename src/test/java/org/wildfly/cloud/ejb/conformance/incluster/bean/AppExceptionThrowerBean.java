package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * CMT SLSB (REQUIRED) used to test @ApplicationException(rollback=true/false).
 *
 * throwRollbackAppException() throws RollbackAppException which has rollback=true.
 * Per EJB §9.2.1 the container must mark the active CMT TX rollback-only before
 * propagating the exception to the client. The client's utx.commit() must therefore
 * throw RollbackException.
 *
 * throwDefaultAppException() throws TestAppException which has the default
 * rollback=false. The TX is NOT doomed — the client may still commit.
 */
@Stateless
@Remote(AppExceptionThrowerRemote.class)
@TransactionAttribute(TransactionAttributeType.REQUIRED)
@PermitAll
public class AppExceptionThrowerBean implements AppExceptionThrowerRemote {

    @Override
    public Result<String> throwRollbackAppException() throws RollbackAppException {
        throw new RollbackAppException("rollback=true app exception from " + System.getProperty("jboss.node.name"));
    }

    @Override
    public Result<String> throwDefaultAppException() throws TestAppException {
        throw new TestAppException("app from " + System.getProperty("jboss.node.name"));
    }

    @Override
    public Result<String> doWork() {
        return new Result<>("ok");
    }
}
