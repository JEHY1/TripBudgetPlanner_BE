package com.ssafy.planner.controller;

import com.ssafy.planner.dto.AttractionPageResponse;
import com.ssafy.planner.dto.AttractionResponse;
import com.ssafy.planner.dto.AttractionTypeResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.service.AttractionService;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 관광지 검색·상세는 로그인 사용자만 호출한다(결정 D2). 유형 목록은 공개. */
@RestController
@RequestMapping("/api/v1")
public class AttractionController {
    private final AttractionService attractionService;

    AttractionController(AttractionService attractionService) {
        this.attractionService = attractionService;
    }

    @GetMapping("/attractions")
    AttractionPageResponse search(
            @RequestParam(required = false) String regionId,
            @RequestParam(required = false) String typeId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return attractionService.search(regionId, typeId, keyword, page, size);
    }

    @GetMapping("/attractions/{attractionId}")
    AttractionResponse get(@PathVariable String attractionId) {
        return attractionService.get(parseId(attractionId));
    }

    @GetMapping("/attraction-types")
    List<AttractionTypeResponse> listTypes() {
        return attractionService.listTypes();
    }

    private static long parseId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0 && value.matches("^[0-9]+$")) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // 형식 오류와 범위 초과를 같은 오류로 응답한다.
        }
        throw ApiException.badRequest("INVALID_ID", "ID는 양의 10진 문자열이어야 합니다.");
    }
}
