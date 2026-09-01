package org.wildfly.cloud.ejb.conformance.incluster.transaction.crash;

import jakarta.annotation.Resource;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.transaction.TransactionManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.logging.Logger;

import org.wildfly.cloud.ejb.conformance.incluster.transaction.local.Foo;

@Stateless
public class CrashServiceBean implements CrashRemote {

    private static final Logger log = Logger.getLogger(CrashServiceBean.class.getName());

    @PersistenceContext(unitName = "foopc")
    private EntityManager em;

    @Resource(lookup = "java:jboss/datasources/PostgreSQLDS")
    private DataSource ds;

    @Resource(lookup = "java:/TransactionManager")
    private TransactionManager tm;

    @Override
    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public void persist(String name) {
        em.createQuery("DELETE FROM Foo").executeUpdate();
        Foo foo = new Foo();
        foo.setName(name);
        foo.incrementBarCount();
        em.persist(foo);
        log.info("persist: JPA work done, TX will commit normally. name=" + name);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public void persistAndCrash(String name) {
        try {
            tm.getTransaction().enlistResource(
                new CrashXAResource(CrashXAResource.CrashPhase.COMMIT));
        } catch (Exception e) {
            throw new RuntimeException("Failed to enlist CrashXAResource", e);
        }

        em.createQuery("DELETE FROM Foo").executeUpdate();
        Foo foo = new Foo();
        foo.setName(name);
        foo.incrementBarCount();
        em.persist(foo);

        log.info("persistAndCrash: JPA work done, TX will halt during commit. name=" + name);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public void persistAndCrashOnPrepare(String name) {
        try {
            tm.getTransaction().enlistResource(
                new CrashXAResource(CrashXAResource.CrashPhase.PREPARE));
        } catch (Exception e) {
            throw new RuntimeException("Failed to enlist CrashXAResource", e);
        }

        em.createQuery("DELETE FROM Foo").executeUpdate();
        Foo foo = new Foo();
        foo.setName(name);
        foo.incrementBarCount();
        em.persist(foo);

        log.info("persistAndCrashOnPrepare: JPA work done, TX will halt during prepare. name=" + name);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public void persistMultipleAndCrash(String[] names) {
        try {
            tm.getTransaction().enlistResource(
                new CrashXAResource(CrashXAResource.CrashPhase.COMMIT));
        } catch (Exception e) {
            throw new RuntimeException("Failed to enlist CrashXAResource", e);
        }

        for (String name : names) {
            Foo foo = new Foo();
            foo.setName(name);
            foo.incrementBarCount();
            em.persist(foo);
        }

        log.info("persistMultipleAndCrash: " + names.length
                + " entities persisted, TX will halt during commit");
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NEVER)
    public int getBarCount(String name) {
        log.info("CrashServiceBean#getBarCount via JDBC on " + System.getProperty("jboss.node.name"));
        try (Connection conn = ds.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT barcount FROM foo WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
                return -1;
            }
        } catch (SQLException e) {
            throw new RuntimeException("JDBC getBarCount failed", e);
        }
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.NEVER)
    public void cleanupDatabase() {
        log.info("cleanupDatabase: clearing foo and jbosststxtable on "
                + System.getProperty("jboss.node.name"));
        try (Connection conn = ds.getConnection()) {
            conn.createStatement().executeUpdate("DELETE FROM foo");
            conn.createStatement().executeUpdate(
                    "DELETE FROM jbosststxtable WHERE 1=1");
        } catch (SQLException e) {
            log.warning("cleanupDatabase failed: " + e.getMessage());
        }
    }
}
