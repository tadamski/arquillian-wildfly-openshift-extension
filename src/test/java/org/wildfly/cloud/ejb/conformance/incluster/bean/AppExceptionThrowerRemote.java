package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Remote interface for a SLSB that demonstrates @ApplicationException behaviour.
 * throwRollbackAppException() throws an @ApplicationException(rollback=true) —
 * the container marks the TX rollback-only and re-throws the exception.
 * throwDefaultAppException() throws an @ApplicationException(rollback=false) —
 * the TX is NOT marked rollback-only; the client may still commit.
 */
@Remote
public interface AppExceptionThrowerRemote {

    /** Throws @ApplicationException(rollback=true) inside the caller's TX. */
    Result<String> throwRollbackAppException() throws RollbackAppException;

    /** Throws @ApplicationException(rollback=false) inside the caller's TX. */
    Result<String> throwDefaultAppException() throws TestAppException;

    /** Normal method — returns without throwing. */
    Result<String> doWork();
}
