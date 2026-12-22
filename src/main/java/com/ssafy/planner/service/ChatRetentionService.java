package com.ssafy.planner.service;

import com.ssafy.planner.repository.ChatRepository;

import java.time.Clock;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 마지막 질문에서 보관 기간(기본 30일)이 지난 대화를 물리 삭제한다. 조회에서는 기간이 지난 순간부터 보이지 않는다. */
@Service
public class ChatRetentionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatRetentionService.class);
    private static final int BATCH = 200;

    private final ChatRepository repository;
    private final ChatTurnStore store;
    private final Clock clock;

    ChatRetentionService(ChatRepository repository, ChatTurnStore store, Clock clock) {
        this.repository = repository;
        this.store = store;
        this.clock = clock;
    }

    /** 잠금을 오래 잡지 않도록 조금씩 나눠 지운다. */
    public void purge() {
        int conversations = 0;
        int deleted;
        do {
            deleted = repository.deleteExpiredConversations(store.aliveAfter(), BATCH);
            conversations += deleted;
        } while (deleted == BATCH);
        do {
            deleted = repository.deleteOldTurnsWithoutAnswer(store.aliveAfter(), BATCH);
        } while (deleted == BATCH);
        do {
            deleted = repository.deleteExpiredMergeRecords(store.aliveAfter(), BATCH);
        } while (deleted == BATCH);
        repository.deleteUsageBefore(LocalDate.now(clock).minusDays(30));
        LOGGER.info("Expired chat conversations deleted: {}", conversations);
    }
}
