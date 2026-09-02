package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.concurrent.Future;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.AsyncResult;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@Asynchronous
@Remote(AsyncEchoRemote.class)
@PermitAll
public class AsyncEchoBean implements AsyncEchoRemote {

    @Override
    public Future<Result<String>> echo(String message) {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new AsyncResult<>(new Result<>(message));
    }
}
