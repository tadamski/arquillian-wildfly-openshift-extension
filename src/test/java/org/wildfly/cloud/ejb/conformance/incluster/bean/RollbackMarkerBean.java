package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.EJBContext;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * CMT SLSB that runs under MANDATORY — it always joins the caller's TX.
 * markRollbackOnly() calls ctx.setRollbackOnly(), permanently dooming the TX.
 * doWork() does nothing but confirm the TX is still alive and not yet doomed.
 */
@Stateless
@Remote(RollbackMarkerRemote.class)
@TransactionAttribute(TransactionAttributeType.MANDATORY)
@PermitAll
public class RollbackMarkerBean implements RollbackMarkerRemote {

    @Resource
    private EJBContext ctx;

    @Override
    public Result<String> markRollbackOnly() {
        ctx.setRollbackOnly();
        return new Result<>("rollback-marked");
    }

    @Override
    public Result<String> doWork() {
        return new Result<>("ok");
    }
}
