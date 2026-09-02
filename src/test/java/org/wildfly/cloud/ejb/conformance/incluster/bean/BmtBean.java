package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionManagement;
import jakarta.ejb.TransactionManagementType;
import jakarta.transaction.UserTransaction;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@TransactionManagement(TransactionManagementType.BEAN)
@Remote(BmtRemote.class)
@PermitAll
public class BmtBean implements BmtRemote {

    @Resource
    private UserTransaction utx;

    @Override
    public Result<String> beginAndCommit() throws Exception {
        utx.begin();
        utx.commit();
        return new Result<>("COMMITTED");
    }

    @Override
    public Result<String> beginAndRollback() throws Exception {
        utx.begin();
        utx.rollback();
        return new Result<>("ROLLEDBACK");
    }

    @Override
    public Result<Integer> getTransactionStatus() throws Exception {
        return new Result<>(utx.getStatus());
    }
}
