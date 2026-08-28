package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;

@Remote
public interface TransactionCheckerRemote {
    void registerForCurrentTx(String key);
    int[] getOutcome(String key);
}
