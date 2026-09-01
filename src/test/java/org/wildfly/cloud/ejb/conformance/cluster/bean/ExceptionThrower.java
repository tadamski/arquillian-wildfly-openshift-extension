package org.wildfly.cloud.ejb.conformance.cluster.bean;

import jakarta.ejb.Remote;

@Remote
public interface ExceptionThrower {
    void throwSystemException();
    void throwApplicationException() throws TestAppException;
}
