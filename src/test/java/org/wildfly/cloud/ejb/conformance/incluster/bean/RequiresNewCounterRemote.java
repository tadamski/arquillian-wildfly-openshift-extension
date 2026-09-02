package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Remote interface for a SLSB whose methods run with REQUIRES_NEW transaction
 * attribute. Each invocation suspends the caller's transaction (if any), starts
 * a fresh one, executes, commits or rolls back the inner TX, then resumes the
 * caller's TX — all transparent to the caller per EJB §8.6.3.4.
 */
@Remote
public interface RequiresNewCounterRemote {

    /**
     * Increments the counter inside a REQUIRES_NEW TX and commits it.
     * The caller's TX (if any) must be unaffected.
     */
    Result<Integer> incrementAndCommit();

    /**
     * Increments the counter inside a REQUIRES_NEW TX then forces a rollback
     * of the inner TX. The caller's TX (if any) must be unaffected.
     */
    Result<Integer> incrementAndRollback();

    /** Returns the current counter value (SUPPORTS so it reads under any TX). */
    Result<Integer> getCount();
}
