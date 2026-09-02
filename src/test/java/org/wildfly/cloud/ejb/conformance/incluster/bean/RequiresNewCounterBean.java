package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.EJBContext;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.annotation.Resource;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * SLSB that implements REQUIRES_NEW semantics per EJB §8.6.3.4.
 *
 * Every business method is annotated @TransactionAttribute(REQUIRES_NEW).
 * The container must:
 *   1. Suspend the caller's active transaction (if any)
 *   2. Start a brand-new transaction for this method
 *   3. After the method returns, commit (or rollback) the inner transaction
 *   4. Resume the caller's transaction
 *
 * incrementAndRollback() marks the inner TX for rollback via setRollbackOnly()
 * so the counter increment is never durably visible, while the caller's TX
 * remains unaffected.
 *
 * getCount() uses SUPPORTS so it participates in whatever TX the caller holds.
 */
@Stateless
@Remote(RequiresNewCounterRemote.class)
@PermitAll
public class RequiresNewCounterBean implements RequiresNewCounterRemote {

    @Resource
    private EJBContext ctx;

    private final AtomicInteger count = new AtomicInteger();

    @Override
    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public Result<Integer> incrementAndCommit() {
        return new Result<>(count.incrementAndGet());
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public Result<Integer> incrementAndRollback() {
        int value = count.incrementAndGet();
        ctx.setRollbackOnly();
        return new Result<>(value);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.SUPPORTS)
    public Result<Integer> getCount() {
        return new Result<>(count.get());
    }
}
