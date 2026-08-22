package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;

import org.jboss.ejb.client.annotation.ClientInterceptors;
import org.wildfly.arquillian.openshift.incluster.failover.bean.Result;

@Remote
@ClientInterceptors(ContextDataInterceptor.class)
public interface ContextDataEcho {
    Result<String> echo(String key);
}
