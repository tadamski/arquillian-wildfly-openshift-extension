package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Remove;
import jakarta.ejb.Stateful;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateful
@Remote(RemovableRemote.class)
@PermitAll
public class RemovableBean implements RemovableRemote {

    private int count;

    @Override
    public Result<Integer> invoke() {
        return new Result<>(++count);
    }

    @Override
    @Remove
    public Result<Integer> finish() {
        return new Result<>(count);
    }
}
