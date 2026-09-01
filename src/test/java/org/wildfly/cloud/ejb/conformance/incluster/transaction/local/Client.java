package org.wildfly.cloud.ejb.conformance.incluster.transaction.local;

import jakarta.ejb.Local;

@Local
public interface Client {

    void performFooTransaction(String fooName) throws Exception;
    void checkBarCount(String fooName, int expectedBarCount) throws Exception;
}
