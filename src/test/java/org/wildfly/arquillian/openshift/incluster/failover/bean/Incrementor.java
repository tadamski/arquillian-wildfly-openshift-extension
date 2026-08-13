package org.wildfly.arquillian.openshift.incluster.failover.bean;

import jakarta.ejb.Remote;
import jakarta.ejb.Remove;

@Remote
public interface Incrementor {
    Result<Integer> increment();

    @Remove
    default void remove() {
    }
}
