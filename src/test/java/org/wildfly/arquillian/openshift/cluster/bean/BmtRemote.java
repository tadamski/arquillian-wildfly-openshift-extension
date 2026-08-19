package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;

import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Remote
public interface BmtRemote {
    Result<String> beginAndCommit() throws Exception;
    Result<String> beginAndRollback() throws Exception;
    Result<Integer> getTransactionStatus() throws Exception;
}
