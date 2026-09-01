package org.wildfly.cloud.ejb.conformance.incluster.transaction.local;

import jakarta.annotation.Resource;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.logging.Logger;

@Stateless
public class ServiceBean implements ServiceRemote {

    private static final Logger log = Logger.getLogger(ServiceBean.class.getName());

    @PersistenceContext(unitName = "foopc")
    private EntityManager em;

    @Resource(lookup = "java:jboss/datasources/PostgreSQLDS")
    private DataSource ds;

    @Override
    @TransactionAttribute(TransactionAttributeType.MANDATORY)
    public void createFoo(String fooName) {
        log.info("ServiceBean#createFoo");
        em.createQuery("DELETE FROM Foo").executeUpdate();
        Foo foo = new Foo();
        foo.setName(fooName);
        em.persist(foo);
    }

    @Override
    @TransactionAttribute(TransactionAttributeType.MANDATORY)
    public void incrementBarCount(String fooName) {
        log.info("ServiceBean#incrementBarCount");
        Foo foo = findFooByName(fooName);
        foo.incrementBarCount();
        log.info("Incremented bar count to " + foo.getBarCount());
        em.persist(foo);
    }

    // JDBC instead of JPA: with 2 replicas sharing one PostgreSQL, Hibernate's L1/L2 cache on the
    // pod that didn't run the TX may not see the committed data, causing spurious NoResultException.
    @Override
    @TransactionAttribute(TransactionAttributeType.NEVER)
    public int getBarCount(String fooName) {
        log.info("ServiceBean#getBarCount via JDBC on " + System.getProperty("jboss.node.name"));
        try (Connection conn = ds.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT barcount FROM foo WHERE name = ?")) {
            ps.setString(1, fooName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int count = rs.getInt(1);
                    log.info("JDBC getBarCount result: " + count);
                    return count;
                }
                throw new RuntimeException("No Foo found with name: " + fooName);
            }
        } catch (SQLException e) {
            throw new RuntimeException("JDBC getBarCount failed", e);
        }
    }

    private Foo findFooByName(String fooName) {
       return (Foo) em.createQuery("select f from Foo f where f.name = :fooName").setParameter("fooName", fooName).getSingleResult();
    }
}
