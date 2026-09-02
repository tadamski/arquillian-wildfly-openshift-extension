package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Remote
public interface BackendEchoRemote {
    Result<String> echo(String message);
}
