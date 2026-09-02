package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Remote
public interface PassivationRemote {
    Result<Integer> invoke();
    Result<Boolean> wasPassivated();
    Result<Boolean> wasActivated();
    void remove();
}
