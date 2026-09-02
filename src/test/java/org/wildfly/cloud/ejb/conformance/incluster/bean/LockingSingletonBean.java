package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.TimeUnit;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.AccessTimeout;
import jakarta.ejb.Lock;
import jakarta.ejb.LockType;
import jakarta.ejb.Singleton;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Singleton
@PermitAll
@AccessTimeout(value = 5, unit = TimeUnit.SECONDS)
public class LockingSingletonBean implements LockingSingletonRemote {

    private int callCount;

    @Override
    @Lock(LockType.WRITE)
    public Result<Long> slowWrite(long sleepMs) {
        callCount++;
        try {
            Thread.sleep(sleepMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new Result<>((long) callCount);
    }

    @Override
    @Lock(LockType.READ)
    public Result<Integer> getCallCount() {
        return new Result<>(callCount);
    }
}
