package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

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

    /** Resets all recorded callback state. */
    Result<String> reset();
}
