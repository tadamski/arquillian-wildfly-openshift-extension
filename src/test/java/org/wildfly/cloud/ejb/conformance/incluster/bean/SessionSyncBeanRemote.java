package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Remote interface for an SFSB that implements SessionSynchronization
 * (EJB §4.3.6). Each TX lifecycle callback is recorded so the test can
 * assert that afterBegin, beforeCompletion, and afterCompletion are all
 * invoked on the correct node for the correct TX outcome.
 */
@Remote
public interface SessionSyncBeanRemote {

    /** Does work inside the current TX. Records are cleared on afterBegin. */
    Result<String> doWork();

    /** Returns whether afterBegin() was called in the current TX. */
    Result<Boolean> wasAfterBeginCalled();

    /** Returns whether beforeCompletion() was called in the last TX. */
    Result<Boolean> wasBeforeCompletionCalled();

    /**
     * Returns the status passed to afterCompletion() in the last TX:
     * jakarta.transaction.Status.STATUS_COMMITTED or STATUS_ROLLEDBACK.
     * Returns -1 if afterCompletion has not yet been called.
     */
    Result<Integer> getAfterCompletionStatus();

    /**
     * Reads all three callback flags in a single NOT_SUPPORTED call so no new
     * TX is started and afterBegin() does not reset the recorded state.
     * Returns [afterBeginCalled, beforeCompletionCalled, afterCompletionStatus].
     */
    Result<int[]> getCallbackSnapshot();

    /**
     * Does work inside a REQUIRED TX and then marks the TX rollback-only.
     * afterBegin fires, beforeCompletion does NOT fire (EJB §4.3.6),
     * afterCompletion fires with STATUS_ROLLEDBACK.
     */
    Result<String> doWorkAndRollback();

    /** Resets all recorded callback state. */
    Result<String> reset();
}
