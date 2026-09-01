package org.wildfly.cloud.ejb.conformance.incluster.http.bean;

import jakarta.ejb.Remote;

@Remote
public interface CallerIdentity {
    String getCallerPrincipal();
    String getNodeName();
}
