package com.payflow.persistence;

import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.time.LocalDate;

@Component
public class SettlementGuard {
    private static final int NAMESPACE = 0x50465953;
    private final EntityManager entityManager;

    public SettlementGuard(EntityManager entityManager) { this.entityManager = entityManager; }

    public void lock(LocalDate businessDate) {
        lock(businessDate, "select pg_advisory_xact_lock(?, ?)");
    }

    private void sharedLock(LocalDate businessDate) {
        // Payments share admission. Settlement close takes the exclusive date lock.
        lock(businessDate, "select pg_advisory_xact_lock_shared(?, ?)");
    }

    private void lock(LocalDate businessDate, String sql) {
        entityManager.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, NAMESPACE);
                statement.setInt(2, Math.toIntExact(businessDate.toEpochDay()));
                statement.execute();
            }
        });
    }

    public void requireOpen(LocalDate businessDate) {
        sharedLock(businessDate);
        if (entityManager.createQuery("select count(w) from SettlementWindowEntity w where w.businessDate = :date and w.status = 'CLOSED'", Long.class)
                .setParameter("date", businessDate).getSingleResult() > 0) {
            throw new IllegalStateException("Settlement window is closed for " + businessDate);
        }
    }
}
