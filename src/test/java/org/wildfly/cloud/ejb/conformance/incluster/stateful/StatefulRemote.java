package org.wildfly.cloud.ejb.conformance.incluster.stateful;

import jakarta.ejb.Remote;

@Remote
public interface StatefulRemote {
    int invoke();
}
