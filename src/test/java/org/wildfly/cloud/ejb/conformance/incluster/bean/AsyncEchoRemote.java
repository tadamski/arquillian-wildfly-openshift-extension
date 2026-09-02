package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.Future;

import jakarta.ejb.Remote;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Remote
public interface AsyncEchoRemote {
    Future<Result<String>> echo(String message);
}
