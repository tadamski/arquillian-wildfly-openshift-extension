package org.wildfly.cloud.ejb.conformance.incluster.failover.bean;

import jakarta.ejb.Remote;
import jakarta.ejb.Stateless;

@Stateless
@Remote(Incrementor.class)
public class StatelessIncrementorBean extends IncrementorBean {
}
