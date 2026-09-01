package org.wildfly.cloud.ejb.conformance.external.stateful;

import jakarta.ejb.Remote;

@Remote
public interface StatefulRemote {
    int invoke();
}
