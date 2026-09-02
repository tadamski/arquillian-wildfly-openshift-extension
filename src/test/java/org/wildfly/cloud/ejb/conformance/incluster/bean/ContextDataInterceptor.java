package org.wildfly.cloud.ejb.conformance.incluster.bean;

import org.jboss.ejb.client.EJBClientInterceptor;
import org.jboss.ejb.client.EJBClientInvocationContext;

public class ContextDataInterceptor implements EJBClientInterceptor {

    public static final String TEST_KEY = "test-key";
    public static final String TEST_VALUE = "test-value";
    public static final String SECOND_KEY = "second-key";
    public static final String SECOND_VALUE = "second-value";

    @Override
    public void handleInvocation(EJBClientInvocationContext context) throws Exception {
        context.getContextData().put(TEST_KEY, TEST_VALUE);
        context.getContextData().put(SECOND_KEY, SECOND_VALUE);
        context.sendRequest();
    }

    @Override
    public Object handleInvocationResult(EJBClientInvocationContext context) throws Exception {
        return context.getResult();
    }
}
