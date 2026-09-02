package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@Remote(BackendEchoRemote.class)
@PermitAll
public class BackendEchoBean implements BackendEchoRemote {

    @Override
    public Result<String> echo(String message) {
        return new Result<>("backend:" + message);
    }
}
