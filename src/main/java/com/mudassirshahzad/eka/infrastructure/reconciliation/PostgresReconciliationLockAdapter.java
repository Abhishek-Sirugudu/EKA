package com.mudassirshahzad.eka.infrastructure.reconciliation;

import com.mudassirshahzad.eka.application.reconciliation.ReconciliationLock;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * PostgreSQL session-level advisory lock implementation of {@link ReconciliationLock}.
 */
@Component
@RequiredArgsConstructor
public class PostgresReconciliationLockAdapter implements ReconciliationLock {

    static final long RECONCILIATION_LOCK_KEY = 78_349_201L;

    private final JdbcTemplate jdbcTemplate;

    @Override
    public boolean tryLock() {
        Boolean acquired = jdbcTemplate.queryForObject(
                "SELECT pg_try_advisory_lock(?)", Boolean.class, RECONCILIATION_LOCK_KEY);
        return Boolean.TRUE.equals(acquired);
    }

    @Override
    public void unlock() {
        jdbcTemplate.queryForObject(
                "SELECT pg_advisory_unlock(?)", Boolean.class, RECONCILIATION_LOCK_KEY);
    }
}
