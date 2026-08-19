package org.wildfly.arquillian.openshift.cluster.bean;

import java.util.concurrent.Future;

import jakarta.ejb.Remote;

import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Remote
public interface AsyncEchoRemote {
    Future<Result<String>> echo(String message);
}
