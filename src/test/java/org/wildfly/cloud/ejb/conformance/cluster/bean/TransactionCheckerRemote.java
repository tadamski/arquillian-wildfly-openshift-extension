package org.wildfly.cloud.ejb.conformance.cluster.bean;

import jakarta.ejb.Remote;

@Remote
public interface TransactionCheckerRemote {
    void registerForCurrentTx(String key);
    int[] getOutcome(String key);
}
