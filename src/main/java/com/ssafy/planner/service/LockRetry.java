package com.ssafy.planner.service;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 교착(deadlock)이나 잠금 대기 실패로 끝난 트랜잭션을 처음부터 다시 실행한다(결정 D48).
 * <ul>
 *   <li>트랜잭션 전체를 다시 시작한다. 바깥 트랜잭션 안에서 부르면 일부만 다시 하게 되므로 거절한다.</li>
 *   <li>실패한 시도는 롤백되므로 그 안에서 만든 알림과 커밋 뒤 푸시(afterCommit)는 남지 않는다.</li>
 *   <li>트랜잭션은 READ COMMITTED로 연다. REPEATABLE READ의 간격 잠금(gap lock)이 서로 다른 여행의 INSERT를 막아
 *       교착하는 것을 줄이고, 여행 행을 잠근 뒤의 일반 SELECT도 방금 커밋된 행을 본다.</li>
 * </ul>
 */
final class LockRetry {
    static final int MAX_ATTEMPTS = 3;
    private static final Logger LOGGER = LoggerFactory.getLogger(LockRetry.class);

    private LockRetry() {
    }

    /** 여행 공유의 쓰기 트랜잭션. READ COMMITTED, 전파는 기본(바깥이 없으므로 새로 연다). */
    static TransactionTemplate readCommitted(PlatformTransactionManager transactionManager, boolean readOnly) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setReadOnly(readOnly);
        return template;
    }

    /** {@code attempt}는 트랜잭션 하나를 열고 닫아야 한다(예: TransactionTemplate.execute). */
    static <T> T run(String operation, Supplier<T> attempt) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(operation + " must start its own transaction to be retried.");
        }
        for (int attemptNumber = 1; ; attemptNumber++) {
            try {
                return attempt.get();
            } catch (PessimisticLockingFailureException exception) {
                if (attemptNumber >= MAX_ATTEMPTS) {
                    LOGGER.warn("{} failed on lock conflict after {} attempts: {}",
                            operation, attemptNumber, exception.getClass().getSimpleName());
                    throw exception;
                }
                LOGGER.info("{} hit a lock conflict ({}); retrying the whole transaction (attempt {})",
                        operation, exception.getClass().getSimpleName(), attemptNumber + 1);
                pause(attemptNumber);
            }
        }
    }

    static void run(String operation, Runnable attempt) {
        run(operation, () -> {
            attempt.run();
            return null;
        });
    }

    private static void pause(int attemptNumber) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(10, 40) * attemptNumber);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry.", exception);
        }
    }
}
