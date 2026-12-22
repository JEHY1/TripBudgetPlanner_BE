package com.ssafy.planner.service;

import com.ssafy.planner.config.TransportProperties;
import com.ssafy.planner.external.TransportApiClient;
import com.ssafy.planner.external.TransportApiClient.City;
import com.ssafy.planner.external.TransportApiClient.Node;
import com.ssafy.planner.external.TransportApiClient.Page;
import com.ssafy.planner.external.TransportApiException;
import com.ssafy.planner.external.TransportApiException.Kind;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.repository.TransportNodeRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 터미널과 역 목록을 TAGO에서 받아 맞춘다. 수단마다 따로 처리해 하나가 실패해도 나머지는 갱신한다. */
@Service
public class TransportNodeSyncService {
    private static final Logger LOGGER = LoggerFactory.getLogger(TransportNodeSyncService.class);
    private static final int MAX_PAGES = 20;
    /** 이보다 많이 사라지면 잘린 응답으로 보고 아무것도 끄지 않는다. */
    private static final double MAX_MISSING_RATIO = 0.2;

    private final TransportProperties properties;
    private final TransportApiClient client;
    private final TransportCaller caller;
    private final TransportNodeRepository repository;
    private final TransactionTemplate transactions;
    private final Clock clock;

    TransportNodeSyncService(
            TransportProperties properties,
            TransportApiClient client,
            TransportCaller caller,
            TransportNodeRepository repository,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.properties = properties;
        this.client = client;
        this.caller = caller;
        this.repository = repository;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 목록이 비어 있는 수단만 받는다(처음 켰을 때). */
    public void syncMissing() {
        sync(true);
    }

    public void syncAll() {
        sync(false);
    }

    private void sync(boolean onlyMissing) {
        if (!properties.enabled()) {
            return;
        }
        if (!properties.hasServiceKey()) {
            LOGGER.warn("Transport node sync skipped: service key is not configured (TAGO_SERVICE_KEY)");
            return;
        }
        for (TransportMode mode : TransportMode.values()) {
            if (!mode.comparable()) {
                continue;
            }
            try {
                int active = repository.countActive(mode);
                if (!onlyMissing || active == 0) {
                    save(mode, active, fetch(mode));
                }
            } catch (TransportApiException exception) {
                LOGGER.warn("Transport node sync failed: mode={} code={}", mode, exception.code());
            } catch (RuntimeException exception) {
                LOGGER.error("Transport node sync failed: mode={} error={}", mode, exception.getClass().getName());
            }
        }
    }

    private List<Node> fetch(TransportMode mode) {
        List<Node> nodes = new ArrayList<>();
        if (mode == TransportMode.TRAIN) {
            for (City city : caller.call(mode, null, client::trainCities)) {
                nodes.addAll(pages(mode, page -> client.trainStations(city, page)));
            }
        } else {
            nodes.addAll(pages(mode, page -> client.busTerminals(mode, page)));
            // 정산용 코드라 운행이 없다
            nodes.removeIf(node -> node.name().contains("수수료") || node.name().equals("통합단말"));
        }
        if (nodes.isEmpty()) {
            throw new TransportApiException(Kind.TEMPORARY, "EMPTY_NODE_LIST");
        }
        return nodes;
    }

    private List<Node> pages(TransportMode mode, IntFunction<Page<Node>> request) {
        List<Node> nodes = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            int number = page;
            Page<Node> result = caller.call(mode, null, () -> request.apply(number));
            nodes.addAll(result.items());
            if (result.last()) {
                return nodes;
            }
        }
        throw new TransportApiException(Kind.TEMPORARY, "TOO_MANY_PAGES");
    }

    private void save(TransportMode mode, int activeBefore, List<Node> nodes) {
        Instant syncedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        long distinct = nodes.stream().map(Node::externalId).distinct().count();
        boolean truncated = distinct < activeBefore * (1 - MAX_MISSING_RATIO);
        Integer deactivated = transactions.execute(status -> {
            repository.upsert(mode, nodes, syncedAt);
            return truncated ? 0 : repository.deactivateNotSyncedSince(mode, syncedAt);
        });
        if (truncated) {
            LOGGER.warn("Transport node list shrank too much, nothing deactivated: mode={} before={} received={}",
                    mode, activeBefore, distinct);
        }
        LOGGER.info("Transport node sync finished: mode={} received={} deactivated={}", mode, distinct, deactivated);
    }
}
