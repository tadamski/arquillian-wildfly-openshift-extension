package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;

import org.jboss.ejb.client.annotation.ClientInterceptors;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Remote
@ClientInterceptors(ContextDataInterceptor.class)
public interface ContextDataEcho {
    Result<String> echo(String key);
}
