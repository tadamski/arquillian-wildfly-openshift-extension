package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.TimeUnit;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateful;
import jakarta.ejb.StatefulTimeout;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateful
@StatefulTimeout(value = 5, unit = TimeUnit.SECONDS)
@Remote(TimeoutStatefulRemote.class)
@PermitAll
public class TimeoutStatefulBean implements TimeoutStatefulRemote {

    private int count;

    @Override
    public Result<Integer> invoke() {
        return new Result<>(++count);
    }

    @Override
    public void remove() {
    }
}
