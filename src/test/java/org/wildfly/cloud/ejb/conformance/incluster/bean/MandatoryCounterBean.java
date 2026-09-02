package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@Remote(MandatoryCounter.class)
@TransactionAttribute(TransactionAttributeType.MANDATORY)
@PermitAll
public class MandatoryCounterBean implements MandatoryCounter {

    private final AtomicInteger count = new AtomicInteger();

    @Override
    public Result<Integer> increment() {
        return new Result<>(count.incrementAndGet());
    }
}
