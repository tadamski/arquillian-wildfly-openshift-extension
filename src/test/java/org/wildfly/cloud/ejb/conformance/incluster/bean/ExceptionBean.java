package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.annotation.security.PermitAll;
import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;

@Stateless
@Remote(ExceptionThrower.class)
@PermitAll
public class ExceptionBean implements ExceptionThrower {

    @Override
    public void throwSystemException() {
        throw new RuntimeException("system from " + System.getProperty("jboss.node.name"));
    }

    @Override
    public void throwApplicationException() throws TestAppException {
        throw new TestAppException("app from " + System.getProperty("jboss.node.name"));
    }
}
