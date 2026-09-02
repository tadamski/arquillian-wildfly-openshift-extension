package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Remote interface for a SLSB whose business method runs with
 * TransactionAttributeType.NEVER (EJB §8.6.3.6).
 * Calling it while a UserTransaction is active must cause the container
 * to throw EJBException on the client side.
 */
@Remote
public interface NeverTxBeanRemote {

    /**
     * Executes with NEVER — must throw EJBException if called inside a TX.
     * Must succeed normally if called without a TX.
     */
    Result<String> doWork();
}
