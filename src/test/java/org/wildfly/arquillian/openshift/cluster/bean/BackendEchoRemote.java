package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;

import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Remote
public interface BackendEchoRemote {
    Result<String> echo(String message);
}
