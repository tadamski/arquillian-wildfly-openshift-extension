package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.io.Serializable;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.PostActivate;
import jakarta.ejb.PrePassivate;
import jakarta.ejb.Remote;
import jakarta.ejb.Remove;
import jakarta.ejb.Stateful;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateful
@Remote(PassivationRemote.class)
@PermitAll
public class PassivationBean implements PassivationRemote, Serializable {

    private static final long serialVersionUID = 1L;

    private int count;
    private boolean passivated;
    private boolean activated;

    @PrePassivate
    public void prePassivate() {
        passivated = true;
    }

    @PostActivate
    public void postActivate() {
        activated = true;
    }

    @Override
    public Result<Integer> invoke() {
        return new Result<>(++count);
    }

    @Override
    public Result<Boolean> wasPassivated() {
        return new Result<>(passivated);
    }

    @Override
    public Result<Boolean> wasActivated() {
        return new Result<>(activated);
    }

    @Override
    @Remove
    public void remove() {
    }
}
