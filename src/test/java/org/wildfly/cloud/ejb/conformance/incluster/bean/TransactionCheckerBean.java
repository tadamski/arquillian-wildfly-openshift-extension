package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Singleton;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;

@Singleton
@PermitAll
public class TransactionCheckerBean implements TransactionCheckerRemote {

    @Resource
    private TransactionSynchronizationRegistry txSyncRegistry;

    private final ConcurrentHashMap<String, AtomicIntegerArray> outcomes = new ConcurrentHashMap<>();

    @Override
    @TransactionAttribute(TransactionAttributeType.MANDATORY)
    public void registerForCurrentTx(String key) {
        AtomicIntegerArray counts = new AtomicIntegerArray(3);
        outcomes.put(key, counts);
        txSyncRegistry.registerInterposedSynchronization(new Synchronization() {
            @Override
            public void beforeCompletion() {
                counts.incrementAndGet(0);
            }

            @Override
            public void afterCompletion(int status) {
                if (status == Status.STATUS_COMMITTED) {
                    counts.incrementAndGet(1);
                } else {
                    counts.incrementAndGet(2);
                }
            }
        });
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
    public int[] getOutcome(String key) {
        AtomicIntegerArray counts = outcomes.get(key);
        if (counts == null) {
            return new int[3];
        }
        return new int[] { counts.get(0), counts.get(1), counts.get(2) };
    }
}
