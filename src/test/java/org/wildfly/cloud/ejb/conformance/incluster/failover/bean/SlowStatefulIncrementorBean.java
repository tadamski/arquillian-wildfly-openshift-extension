package org.wildfly.cloud.ejb.conformance.incluster.failover.bean;

import jakarta.ejb.Remote;
import jakarta.ejb.Stateful;

@Stateful
@Remote(Incrementor.class)
public class SlowStatefulIncrementorBean extends IncrementorBean {

    @Override
    public Result<Integer> increment() {
        try {
            Thread.sleep(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return super.increment();
    }
}
