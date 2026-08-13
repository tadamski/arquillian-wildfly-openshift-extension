package org.wildfly.arquillian.openshift.incluster.http.bean;

import jakarta.ejb.Remote;

@Remote
public interface CallerIdentity {
    String getCallerPrincipal();
    String getNodeName();
}
