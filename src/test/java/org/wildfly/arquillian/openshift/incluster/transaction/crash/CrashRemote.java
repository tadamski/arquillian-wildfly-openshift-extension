package org.wildfly.arquillian.openshift.incluster.transaction.crash;

import jakarta.ejb.Remote;

@Remote
public interface CrashRemote {
    void persist(String name);
    void persistAndCrash(String name);
    void persistAndCrashOnPrepare(String name);
    int getBarCount(String name);
}
