package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@Remote(SyncCounter.class)
@TransactionAttribute(TransactionAttributeType.MANDATORY)
@PermitAll
public class SyncCounterBean implements SyncCounter {

    @Resource
    private TransactionSynchronizationRegistry txSyncRegistry;

    @Override
    public Result<Boolean> invoke() {
        txSyncRegistry.registerInterposedSynchronization(new Synchronization() {
            @Override
            public void beforeCompletion() {}

            @Override
            public void afterCompletion(int status) {}
        });
        return new Result<>(true);
    }
}
