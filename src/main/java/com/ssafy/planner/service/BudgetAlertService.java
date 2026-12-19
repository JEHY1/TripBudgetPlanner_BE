package com.ssafy.planner.service;

import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.TripRepository;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 지출 저장·예산 변경 직후의 예산 알림(결정 D37).
 * <ul>
 *   <li>저장 트랜잭션이 커밋된 뒤 별도 스레드의 새 트랜잭션에서 판정한다. 저장이 롤백되면 판정하지 않고,
 *       판정이나 푸시가 실패해도 저장 응답에는 영향이 없다.</li>
 *   <li>여행 행을 잠근 뒤 원장을 다시 집계하므로 동시에 저장한 지출과 23:00 배치는 차례로 판정된다.
 *       최종 중복 방지는 {@code notifications.dedupe_key}다.</li>
 *   <li>놓친 알림(판정 실패, 커밋 직후 프로세스 종료)은 여행 기간 안이면 23:00 배치가 만든다.</li>
 * </ul>
 */
@Service
public class BudgetAlertService {
    private static final Logger LOGGER = LoggerFactory.getLogger(BudgetAlertService.class);
    private static final int THREADS = 2;
    private static final int QUEUE_CAPACITY = 1_000;
    private static final int SHUTDOWN_WAIT_SECONDS = 5;

    private final TripRepository tripRepository;
    private final ReportCalculator calculator;
    private final ReportNotificationGenerator notificationGenerator;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            THREADS, THREADS, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(QUEUE_CAPACITY), runnable -> {
                Thread thread = new Thread(runnable, "budget-alert");
                thread.setDaemon(true);
                return thread;
            });

    BudgetAlertService(
            TripRepository tripRepository,
            ReportCalculator calculator,
            ReportNotificationGenerator notificationGenerator,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.tripRepository = tripRepository;
        this.calculator = calculator;
        this.notificationGenerator = notificationGenerator;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 지출이 늘었을 때. 오늘 권장액은 그 지출이 오늘(Asia/Seoul) 지출일 때만 판정한다. */
    void expenseIncreased(long tripId, LocalDate spentOn) {
        LocalDate today = LocalDate.now(clock);
        evaluateAfterCommit(tripId, today, spentOn.equals(today));
    }

    /** 전체 예산 값이 바뀌었을 때. 오늘 쓴 돈이 늘어난 것이 아니므로 오늘 권장액은 판정하지 않는다. */
    void budgetChanged(long tripId) {
        evaluateAfterCommit(tripId, LocalDate.now(clock), false);
    }

    private void evaluateAfterCommit(long tripId, LocalDate today, boolean checkDailyTarget) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            submit(tripId, today, checkDailyTarget);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                submit(tripId, today, checkDailyTarget);
            }
        });
    }

    /** afterCommit의 예외는 저장 요청으로 전파되므로 여기서 막는다. */
    private void submit(long tripId, LocalDate today, boolean checkDailyTarget) {
        try {
            executor.execute(() -> evaluate(tripId, today, checkDailyTarget));
        } catch (RuntimeException exception) {
            LOGGER.warn("Budget alert check for trip {} was not scheduled: {}",
                    tripId, exception.getClass().getName());
        }
    }

    private void evaluate(long tripId, LocalDate today, boolean checkDailyTarget) {
        try {
            transactions.executeWithoutResult(status -> {
                Optional<TripRecord> trip = tripRepository.lockActiveTripById(tripId)
                        .filter(row -> row.completedAt() == null);
                if (trip.isPresent()) {
                    notificationGenerator.createThresholdAlerts(
                            null, trip.get(), calculator.summarize(trip.get(), today), checkDailyTarget);
                }
            });
        } catch (RuntimeException exception) {
            LOGGER.error("Budget alert check failed for trip {}: {}", tripId, exception.getClass().getName());
        }
    }

    /** 배포로 종료될 때 이미 커밋된 지출의 판정을 잠깐 기다린다. */
    @PreDestroy
    void shutdown() throws InterruptedException {
        executor.shutdown();
        executor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS);
    }
}
