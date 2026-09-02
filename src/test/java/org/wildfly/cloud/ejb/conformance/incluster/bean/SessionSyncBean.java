package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.EJBContext;
import jakarta.ejb.Remote;
import jakarta.ejb.SessionSynchronization;
import jakarta.ejb.Stateful;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * SFSB implementing SessionSynchronization (EJB §4.3.6).
 *
 * The container must call:
 *   afterBegin()         — after the TX is started and associated with the instance
 *   beforeCompletion()   — before the TX commits (not called on rollback)
 *   afterCompletion(int) — after the TX ends (commit or rollback)
 *
 * All callbacks run on the pod that owns the SFSB instance. Over HTTP,
 * the TX context is propagated to this pod, so the callbacks fire here.
 */
@Stateful
@Remote(SessionSyncBeanRemote.class)
@TransactionAttribute(TransactionAttributeType.REQUIRED)
@PermitAll
public class SessionSyncBean implements SessionSyncBeanRemote, SessionSynchronization {

    @Resource
    private EJBContext ctx;

    private boolean afterBeginCalled = false;
    private boolean beforeCompletionCalled = false;
    private int afterCompletionStatus = -1;

    // ── SessionSynchronization ───────────────────────────────────────────────

    @Override
    public void afterBegin() {
        afterBeginCalled = true;
        beforeCompletionCalled = false;
        afterCompletionStatus = -1;
    }

    @Override
    public void beforeCompletion() {
        beforeCompletionCalled = true;
    }

    @Override
    public void afterCompletion(boolean committed) {
        afterCompletionStatus = committed
                ? jakarta.transaction.Status.STATUS_COMMITTED
                : jakarta.transaction.Status.STATUS_ROLLEDBACK;
    }

    // ── Business methods ─────────────────────────────────────────────────────

    @Override
    public Result<String> doWork() {
        return new Result<>("done");
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public Result<Boolean> wasAfterBeginCalled() {
        return new Result<>(afterBeginCalled);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public Result<Boolean> wasBeforeCompletionCalled() {
        return new Result<>(beforeCompletionCalled);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public Result<Integer> getAfterCompletionStatus() {
        return new Result<>(afterCompletionStatus);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public Result<int[]> getCallbackSnapshot() {
        return new Result<>(new int[]{
            afterBeginCalled ? 1 : 0,
            beforeCompletionCalled ? 1 : 0,
            afterCompletionStatus
        });
    }

    @Override
    public Result<String> doWorkAndRollback() {
        ctx.setRollbackOnly();
        return new Result<>("rollback-only set");
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public Result<String> reset() {
        afterBeginCalled = false;
        beforeCompletionCalled = false;
        afterCompletionStatus = -1;
        return new Result<>("reset");
    }
}
