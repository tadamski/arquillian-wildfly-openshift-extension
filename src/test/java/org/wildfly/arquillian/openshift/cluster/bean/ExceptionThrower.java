package org.wildfly.arquillian.openshift.cluster.bean;

import jakarta.ejb.Remote;

@Remote
public interface ExceptionThrower {
    void throwSystemException();
    void throwApplicationException() throws TestAppException;
}
