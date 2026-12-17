package com.ssafy.planner.service;

import com.ssafy.planner.dto.AttractionPageResponse;
import com.ssafy.planner.dto.AttractionResponse;
import com.ssafy.planner.dto.AttractionTypeResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.AttractionRecord;
import com.ssafy.planner.repository.AttractionRepository;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AttractionService {
    static final int MAX_KEYWORD_LENGTH = 200;

    private final AttractionRepository repository;

    public AttractionService(AttractionRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public AttractionPageResponse search(String regionId, String typeId, String keyword, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiException.badRequest("INVALID_PAGE", "페이지와 페이지 크기를 확인해 주세요.");
        }
        Long parsedRegionId = parseOptionalId(regionId, "INVALID_REGION");
        Long parsedTypeId = parseOptionalId(typeId, "INVALID_ATTRACTION_TYPE");
        String normalizedKeyword = keyword == null ? null : keyword.trim();
        if (normalizedKeyword != null && normalizedKeyword.length() > MAX_KEYWORD_LENGTH) {
            throw ApiException.badRequest("INVALID_KEYWORD", "검색어는 200자 이하로 입력해 주세요.");
        }
        if (normalizedKeyword != null && normalizedKeyword.isEmpty()) {
            normalizedKeyword = null;
        }
        long totalElements = repository.countActive(parsedRegionId, parsedTypeId, normalizedKeyword);
        List<AttractionResponse> items = totalElements == 0
                ? List.of()
                : repository.searchActive(parsedRegionId, parsedTypeId, normalizedKeyword, page, size).stream()
                        .map(AttractionService::toResponse)
                        .toList();
        int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + size - 1) / size);
        return new AttractionPageResponse(items, page, size, totalElements, totalPages);
    }

    @Transactional(readOnly = true)
    public AttractionResponse get(long attractionId) {
        return repository.findActive(attractionId)
                .map(AttractionService::toResponse)
                .orElseThrow(ApiException::notFound);
    }

    @Transactional(readOnly = true)
    public List<AttractionTypeResponse> listTypes() {
        return repository.listTypes().stream()
                .map(type -> new AttractionTypeResponse(Long.toString(type.id()), type.code(), type.name()))
                .toList();
    }

    private static Long parseOptionalId(String value, String code) {
        if (value == null) {
            return null;
        }
        if (!value.matches("^[0-9]+$")) {
            throw ApiException.badRequest(code, "ID는 양의 10진 문자열이어야 합니다.");
        }
        try {
            long id = Long.parseLong(value);
            if (id < 1) {
                throw ApiException.badRequest(code, "ID는 양의 10진 문자열이어야 합니다.");
            }
            return id;
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest(code, "ID 범위를 확인해 주세요.");
        }
    }

    private static AttractionResponse toResponse(AttractionRecord attraction) {
        return new AttractionResponse(
                Long.toString(attraction.id()),
                attraction.externalContentId(),
                attraction.name(),
                attraction.description(),
                Long.toString(attraction.regionId()),
                attraction.typeId() == null ? null : Long.toString(attraction.typeId()),
                attraction.address(),
                attraction.imageUrl());
    }
}
