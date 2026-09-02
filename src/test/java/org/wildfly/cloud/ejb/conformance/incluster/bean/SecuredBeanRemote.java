package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.Remote;
import org.wildfly.cloud.ejb.conformance.incluster.failover.bean.Result;

/**
 * Remote interface for a bean with role-restricted methods.
 * pingUser()  is accessible to role "user" (alice has this role).
 * pingAdmin() is accessible to role "admin" (alice does NOT have this role).
 * Both are used to test EJBAccessException enforcement over HTTP.
 */
@Remote
public interface SecuredBeanRemote {

    /** Requires role "user". alice can call this. */
    Result<String> pingUser();

    /** Requires role "admin". alice cannot call this. */
    Result<String> pingAdmin();
}
