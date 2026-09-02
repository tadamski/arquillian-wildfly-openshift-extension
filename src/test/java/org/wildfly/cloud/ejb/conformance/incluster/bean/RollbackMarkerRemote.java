package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Remote interface for a CMT SLSB that participates in the caller's TX
 * (MANDATORY) and optionally marks it for rollback via setRollbackOnly().
 * Used to test that EJB §8.3.4.2 setRollbackOnly propagates correctly
 * back to the client over EJB-over-HTTP.
 */
@Remote
public interface RollbackMarkerRemote {

    /**
     * Executes inside the caller's TX and marks it rollback-only.
     * After this returns, the TX is permanently doomed —
     * the client's utx.commit() must throw RollbackException.
     */
    Result<String> markRollbackOnly();

    /**
     * Executes inside the caller's TX without marking it rollback-only.
     * The client may still commit normally after this call.
     */
    Result<String> doWork();
}
