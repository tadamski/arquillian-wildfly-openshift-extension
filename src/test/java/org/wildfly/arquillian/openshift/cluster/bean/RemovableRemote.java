package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;
import jakarta.ejb.Remove;

import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Remote
public interface RemovableRemote {
    Result<Integer> invoke();

    @Remove
    Result<Integer> finish();
}
