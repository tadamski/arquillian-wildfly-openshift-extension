package org.wildfly.cloud.ejb.conformance.incluster.http.bean;

import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateless;

@Stateless
@Remote(CallerIdentity.class)
@PermitAll
public class CallerIdentityBean implements CallerIdentity {

    @Resource
    private SessionContext ctx;

    @Override
    public String getCallerPrincipal() {
        return ctx.getCallerPrincipal().getName();
    }

    @Override
    public String getNodeName() {
        return System.getProperty("jboss.node.name");
    }
}
