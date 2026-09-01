package org.wildfly.cloud.ejb.conformance.incluster.transaction.crash;

import jakarta.ejb.Remote;

@Remote
public interface CrashRemote {
    void persist(String name);
    void persistAndCrash(String name);
    void persistAndCrashOnPrepare(String name);
    void persistMultipleAndCrash(String[] names);
    int getBarCount(String name);
    void cleanupDatabase();
}
