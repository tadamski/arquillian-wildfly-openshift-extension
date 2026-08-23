package org.wildfly.arquillian.openshift.incluster.transaction.crash;

import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import java.util.logging.Logger;

/**
 * XA resource that halts the JVM during a specified 2PC phase.
 * Used to simulate mid-transaction crashes for recovery testing.
 */
public class CrashXAResource implements XAResource {

    private static final Logger log = Logger.getLogger(CrashXAResource.class.getName());

    public enum CrashPhase { COMMIT, PREPARE }

    private final CrashPhase crashPhase;
    private int txTimeout = 300;

    public CrashXAResource(CrashPhase crashPhase) {
        this.crashPhase = crashPhase;
    }

    @Override
    public void commit(Xid xid, boolean onePhase) throws XAException {
        if (crashPhase == CrashPhase.COMMIT) {
            log.severe("CrashXAResource: halting JVM during COMMIT phase");
            Runtime.getRuntime().halt(1);
        }
    }

    @Override
    public int prepare(Xid xid) throws XAException {
        if (crashPhase == CrashPhase.PREPARE) {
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
