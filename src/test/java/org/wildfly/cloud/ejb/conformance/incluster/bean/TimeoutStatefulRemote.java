package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import jakarta.ejb.Remove;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Remote
public interface TimeoutStatefulRemote {
    Result<Integer> invoke();

    @Remove
    void remove();
}
