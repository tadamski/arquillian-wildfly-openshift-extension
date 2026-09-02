package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * CMT SLSB whose doWork() runs with NEVER.
 * Per EJB §8.6.3.6: if the client calls this method while associated with
 * a transaction context, the container throws EJBException (wrapping an
 * InvalidTransactionException or similar) before the method body executes.
 */
@Stateless
@Remote(NeverTxBeanRemote.class)
@TransactionAttribute(TransactionAttributeType.NEVER)
@PermitAll
public class NeverTxBean implements NeverTxBeanRemote {

    @Override
    public Result<String> doWork() {
        return new Result<>("ok");
    }
}
