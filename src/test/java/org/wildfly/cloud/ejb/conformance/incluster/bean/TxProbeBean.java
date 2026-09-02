package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.Future;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.AsyncResult;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.transaction.Status;
import jakarta.transaction.TransactionSynchronizationRegistry;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@PermitAll
public class TxProbeBean implements TxProbeRemote {

    @Resource
    private TransactionSynchronizationRegistry txSyncRegistry;

    @Override
    @TransactionAttribute(TransactionAttributeType.MANDATORY)
    public Result<Boolean> checkTxMandatory() {
        return new Result<>(isTransactionActive());
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.SUPPORTS)
    public Result<Boolean> checkTxSupports() {
        return new Result<>(isTransactionActive());
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public Result<Boolean> checkTxNotSupported() {
        return new Result<>(isTransactionActive());
    }

    @Override
    @Asynchronous
    @TransactionAttribute(TransactionAttributeType.SUPPORTS)
    public Future<Result<Boolean>> asyncCheckTx() {
        return new AsyncResult<>(new Result<>(isTransactionActive()));
    }

    private boolean isTransactionActive() {
        int status = txSyncRegistry.getTransactionStatus();
        return status == Status.STATUS_ACTIVE
                || status == Status.STATUS_MARKED_ROLLBACK;
    }
}
