package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.external.TourApiClient;
import com.ssafy.planner.external.TourApiException;
import com.ssafy.planner.repository.AttractionRepository;
import com.ssafy.planner.repository.AttractionRepository.DescriptionState;
import com.ssafy.planner.service.TourApiCallBudget.Purpose;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

/**
 * 장소 소개를 처음 필요할 때 한 번만 받아 저장한다(결정 D41). 하루 한도를 다 썼거나 실패하면 소개 없이 돌려주고
 * 다음에 다시 시도한다. 외부를 부르므로 DB 트랜잭션 밖에서 부른다.
 */
@Service
public class AttractionDescriptionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AttractionDescriptionService.class);
    private static final int MAX_LENGTH = 5000;

    private final AttractionRepository repository;
    private final TourApiClient client;
    private final TourApiProperties properties;
    private final TourApiCallBudget budget;
    private final Clock clock;

    AttractionDescriptionService(
            AttractionRepository repository,
            TourApiClient client,
            TourApiProperties properties,
            TourApiCallBudget budget,
            Clock clock) {
        this.repository = repository;
        this.client = client;
        this.properties = properties;
        this.budget = budget;
        this.clock = clock;
    }

    public Optional<String> find(long attractionId, Duration timeout) {
        DescriptionState state = repository.findDescriptionState(attractionId).orElse(null);
        if (state == null) {
            return Optional.empty();
        }
        if (state.description() != null || state.checkedAt() != null) {
            return Optional.ofNullable(state.description());
        }
        if (!properties.hasServiceKey() || !budget.tryAcquire(Purpose.DETAIL)) {
            return Optional.empty();
        }
        String description;
        try {
            description = plainText(client.fetchOverview(state.externalContentId(), timeout));
        } catch (TourApiException exception) {
            LOGGER.warn("Attraction description fetch failed: {}", exception.code());
            return Optional.empty();
        }
        repository.saveDescription(attractionId, description, clock.instant());
        return Optional.ofNullable(description);
    }

    /** 원본에 섞인 줄바꿈 태그와 HTML 문자를 일반 텍스트로 바꾼다. */
    static String plainText(String overview) {
        if (overview == null) {
            return null;
        }
        String text = HtmlUtils.htmlUnescape(overview
                        .replaceAll("(?i)<br\\s*/?>", "\n")
                        .replaceAll("</?[a-zA-Z][^>]*>", ""))
                .replaceAll("[\\p{Cntrl}&&[^\n]]", " ")
                .replaceAll("[ \\u00A0]+", " ")
                .replaceAll(" ?\n[ \n]*", "\n")
                .strip();
        if (text.isEmpty()) {
            return null;
        }
        return AttractionSyncService.truncate(text, MAX_LENGTH);
    }
}
