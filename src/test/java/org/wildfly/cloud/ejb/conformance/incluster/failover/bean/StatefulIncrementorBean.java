package org.wildfly.cloud.ejb.conformance.incluster.failover.bean;

import jakarta.ejb.Remote;
import jakarta.ejb.Stateful;

@Stateful
@Remote(Incrementor.class)
public class StatefulIncrementorBean extends IncrementorBean {
}
