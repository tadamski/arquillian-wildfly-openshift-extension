package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;

import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Remote
public interface PassivationRemote {
    Result<Integer> invoke();
    Result<Boolean> wasPassivated();
    Result<Boolean> wasActivated();
    void remove();
}
