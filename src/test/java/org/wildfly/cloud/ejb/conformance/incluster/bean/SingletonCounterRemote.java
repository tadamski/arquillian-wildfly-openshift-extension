package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Remote interface for a Singleton session bean (EJB §4.8).
 * The Singleton lives in the service JAR (2-replica StatefulSet).
 * Each pod has exactly one instance — calls to a given pod always
 * hit the same object, so the counter never resets between calls
 * to the same pod.
 */
@Remote
public interface SingletonCounterRemote {

    /** Increments and returns the per-pod counter. */
    Result<Integer> increment();

    /** Returns the current counter value without incrementing. */
    Result<Integer> getCount();
}
