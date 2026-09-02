package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.ApplicationException;

@ApplicationException(rollback = false)
public class TestAppException extends Exception {
    private static final long serialVersionUID = 1L;

    public TestAppException(String message) {
        super(message);
    }
}
