package org.wildfly.cloud.ejb.conformance.incluster.bean;

import javax.naming.InitialContext;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Incrementor;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@Remote(ForwardingRemote.class)
@PermitAll
public class ForwardingBean implements ForwardingRemote {

    @Override
    public Result<String> forward() {
        try {
            InitialContext ic = new InitialContext();
            Incrementor delegate = (Incrementor) ic.lookup(
                    "java:module/StatelessIncrementorBean!" + Incrementor.class.getName());
            Result<Integer> result = delegate.increment();
            return new Result<>("forwarded:" + result.getValue());
        } catch (Exception e) {
            throw new RuntimeException("Forward failed", e);
        }
    }
}
