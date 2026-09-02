package org.wildfly.cloud.ejb.conformance.incluster.bean;

import jakarta.ejb.ApplicationException;

/**
 * Application exception declared with rollback=true (EJB §9.2.1).
 * When thrown from a CMT bean method, the container must mark the
 * current transaction rollback-only before re-throwing it to the client.
 * This differs from TestAppException (rollback=false, the default).
 */
@ApplicationException(rollback = true)
public class RollbackAppException extends Exception {

    private static final long serialVersionUID = 1L;

    public RollbackAppException(String message) {
        super(message);
    }
}
