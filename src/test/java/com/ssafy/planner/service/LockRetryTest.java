package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class LockRetryTest {
    @Test
    void retriesLockConflictsUpToThreeAttempts() {
        AtomicInteger calls = new AtomicInteger();
        assertEquals("ok", LockRetry.run("test", () -> {
            if (calls.incrementAndGet() < 3) {
                throw new DeadlockLoserDataAccessException("deadlock", null);
            }
            return "ok";
        }));
        assertEquals(3, calls.get());

        AtomicInteger failing = new AtomicInteger();
        assertThrows(CannotAcquireLockException.class, () -> LockRetry.run("test", () -> {
            failing.incrementAndGet();
            throw new CannotAcquireLockException("deadlock");
        }));
        assertEquals(LockRetry.MAX_ATTEMPTS, failing.get());
    }

    @Test
    void otherFailuresAreNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(DataIntegrityViolationException.class, () -> LockRetry.run("test", () -> {
            calls.incrementAndGet();
            throw new DataIntegrityViolationException("duplicate");
        }));
        assertEquals(1, calls.get());
    }

    /** 바깥 트랜잭션 안에서 다시 하면 일부만 다시 하게 된다. */
    @Test
    void refusesToRunInsideAnOuterTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(IllegalStateException.class, () -> LockRetry.run("test", () -> "never"));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
}
