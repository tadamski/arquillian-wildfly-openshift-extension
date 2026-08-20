package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;

import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Stateless
@Remote(BackendEchoRemote.class)
@PermitAll
public class BackendEchoBean implements BackendEchoRemote {

    @Override
    public Result<String> echo(String message) {
        return new Result<>("backend:" + message);
    }
}
