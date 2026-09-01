package org.wildfly.cloud.ejb.conformance.incluster.transaction.crash;

import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import java.io.Serializable;
import java.util.logging.Logger;

/**
 * XA resource that halts the JVM during a specified 2PC phase.
 * Used to simulate mid-transaction crashes for recovery testing.
 *
 * Implements Serializable so Narayana can persist and restore it
 * from the TX log. The transient shouldCrash flag defaults to false
 * after deserialization, so recovery commit/prepare is a no-op —
 * the recovery manager can clean up the TX log entry.
 */
public class CrashXAResource implements XAResource, Serializable {

    private static final long serialVersionUID = 1L;
    private static final Logger log = Logger.getLogger(CrashXAResource.class.getName());

    public enum CrashPhase { COMMIT, PREPARE }

    private final CrashPhase crashPhase;
    private int txTimeout = 300;
    private transient boolean shouldCrash = true;

    public CrashXAResource(CrashPhase crashPhase) {
        this.crashPhase = crashPhase;
    }

    @Override
    public void commit(Xid xid, boolean onePhase) throws XAException {
        if (shouldCrash && crashPhase == CrashPhase.COMMIT) {
            log.severe("CrashXAResource: halting JVM during COMMIT phase");
            Runtime.getRuntime().halt(1);
        }
        log.info("CrashXAResource: recovery commit (no-op)");
    }

    @Override
    public int prepare(Xid xid) throws XAException {
        if (shouldCrash && crashPhase == CrashPhase.PREPARE) {
            log.severe("CrashXAResource: halting JVM during PREPARE phase");
            Runtime.getRuntime().halt(1);
        }
        return XA_OK;
    }

    @Override public void start(Xid xid, int flags) throws XAException {}
    @Override public void end(Xid xid, int flags) throws XAException {}
    @Override public void forget(Xid xid) throws XAException {}
    @Override public void rollback(Xid xid) throws XAException {}
    @Override public Xid[] recover(int flag) throws XAException { return new Xid[0]; }
    @Override public boolean isSameRM(XAResource xaRes) throws XAException { return false; }
    @Override public int getTransactionTimeout() throws XAException { return txTimeout; }
    @Override public boolean setTransactionTimeout(int seconds) throws XAException {
        txTimeout = seconds;
        return true;
    }
}
