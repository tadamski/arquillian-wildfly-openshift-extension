package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.Future;

import jakarta.ejb.Remote;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Remote
public interface TxProbeRemote {
    Result<Boolean> checkTxMandatory();
    Result<Boolean> checkTxSupports();
    Result<Boolean> checkTxNotSupported();
    Future<Result<Boolean>> asyncCheckTx();
}
