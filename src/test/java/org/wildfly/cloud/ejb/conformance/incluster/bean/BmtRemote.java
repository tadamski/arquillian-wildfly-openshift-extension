package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Remote
public interface BmtRemote {
    Result<String> beginAndCommit() throws Exception;
    Result<String> beginAndRollback() throws Exception;
    Result<Integer> getTransactionStatus() throws Exception;
}
