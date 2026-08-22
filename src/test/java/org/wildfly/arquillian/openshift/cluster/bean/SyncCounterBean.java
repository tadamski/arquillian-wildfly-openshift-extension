package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;

import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Stateless
@Remote(SyncCounter.class)
@TransactionAttribute(TransactionAttributeType.MANDATORY)
@PermitAll
public class SyncCounterBean implements SyncCounter {

    @Resource
    private TransactionSynchronizationRegistry txSyncRegistry;

    @Override
    public Result<Boolean> invoke(boolean expectCommit) {
        final boolean[] called = {false, false};
        txSyncRegistry.registerInterposedSynchronization(new Synchronization() {
            @Override
            public void beforeCompletion() {
                called[0] = true;
            }

            @Override
            public void afterCompletion(int status) {
                called[1] = true;
            }
        });
        return new Result<>(true);
    }
}
