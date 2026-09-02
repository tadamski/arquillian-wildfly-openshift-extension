package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.ConcurrencyManagement;
import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.Remote;
import jakarta.ejb.Singleton;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Singleton session bean (EJB §4.8).
 * One instance per pod — the AtomicInteger counter is shared across all
 * callers on the same pod and persists for the lifetime of the pod.
 * Uses BMC (Bean-Managed Concurrency) with AtomicInteger to avoid
 * container-managed lock contention across HTTP calls in tests.
 */
@Singleton
@Remote(SingletonCounterRemote.class)
@ConcurrencyManagement(ConcurrencyManagementType.BEAN)
@PermitAll
public class SingletonCounterBean implements SingletonCounterRemote {

    private final AtomicInteger count = new AtomicInteger();

    @Override
    public Result<Integer> increment() {
        return new Result<>(count.incrementAndGet());
    }

    @Override
    public Result<Integer> getCount() {
        return new Result<>(count.get());
    }
}
