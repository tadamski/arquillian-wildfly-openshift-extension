package org.wildfly.cloud.ejb.conformance.incluster.failover.bean;

import jakarta.ejb.Remote;
import jakarta.ejb.Stateful;

@Stateful(passivationCapable = false)
@Remote(Incrementor.class)
public class PassivationDisabledStatefulIncrementorBean extends IncrementorBean {
}
