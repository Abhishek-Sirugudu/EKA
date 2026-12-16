package com.mudassirshahzad.eka.infrastructure.reconciliation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PostgresReconciliationLockAdapterTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void tryLockReturnsTrueWhenPostgresGrantsAdvisoryLock() {
        when(jdbcTemplate.queryForObject(
                "SELECT pg_try_advisory_lock(?)",
                Boolean.class,
                PostgresReconciliationLockAdapter.RECONCILIATION_LOCK_KEY))
                .thenReturn(Boolean.TRUE);

        PostgresReconciliationLockAdapter adapter = new PostgresReconciliationLockAdapter(jdbcTemplate);

        assertThat(adapter.tryLock()).isTrue();
    }

    @Test
    void tryLockReturnsFalseWhenPostgresDeniesOrReturnsNull() {
        when(jdbcTemplate.queryForObject(
                "SELECT pg_try_advisory_lock(?)",
                Boolean.class,
                PostgresReconciliationLockAdapter.RECONCILIATION_LOCK_KEY))
                .thenReturn(Boolean.FALSE)
                .thenReturn(null);

        PostgresReconciliationLockAdapter adapter = new PostgresReconciliationLockAdapter(jdbcTemplate);

        assertThat(adapter.tryLock()).isFalse();
        assertThat(adapter.tryLock()).isFalse();
    }

    @Test
    void unlockReleasesAdvisoryLock() {
        PostgresReconciliationLockAdapter adapter = new PostgresReconciliationLockAdapter(jdbcTemplate);

        adapter.unlock();

        verify(jdbcTemplate).queryForObject(
                "SELECT pg_advisory_unlock(?)",
                Boolean.class,
                PostgresReconciliationLockAdapter.RECONCILIATION_LOCK_KEY);
    }
}
