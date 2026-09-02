package org.wildfly.cloud.ejb.conformance.incluster.bean;

import java.util.HashMap;
import java.util.Map;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.InvocationContext;

import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

@Stateless
@Remote(ContextDataEcho.class)
@PermitAll
public class ContextDataEchoBean implements ContextDataEcho {

    private Map<String, Object> capturedContextData;

    @AroundInvoke
    public Object captureContext(InvocationContext ctx) throws Exception {
        capturedContextData = new HashMap<>(ctx.getContextData());
        return ctx.proceed();
    }

    @Override
    public Result<String> echo(String key) {
        if (capturedContextData == null || !capturedContextData.containsKey(key)) {
            return new Result<>(null);
        }
        return new Result<>(String.valueOf(capturedContextData.get(key)));
    }
}
