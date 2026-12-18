package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.hasEntry;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class ExpenseApiIntegrationTest extends ApiIntegrationTestSupport {

    @Test
    void createExpenseValidatesAndReplaysIdempotently() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long placeId = insertPlace(tripId, "Gyeongbokgung", 10_000L);
        String path = "/api/v1/trips/" + tripId + "/expenses";
        String key = UUID.randomUUID().toString();
        String body = "{\"tripPlaceId\":\"" + placeId + "\",\"category\":\"admission\",\"amount\":3000,"
                + "\"spentOn\":\"" + today() + "\"}";

        mockMvc.perform(postJson(path, bearer, null, body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mockMvc.perform(postJson(path, bearer, "not-a-uuid", body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_INVALID"));

        String created = mockMvc.perform(postJson(path, bearer, key, body))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
                .andExpect(jsonPath("$.tripId").value(Long.toString(tripId)))
                .andExpect(jsonPath("$.tripPlaceId").value(Long.toString(placeId)))
                .andExpect(jsonPath("$.receiptId").isEmpty())
                .andExpect(jsonPath("$.category").value("admission"))
                .andExpect(jsonPath("$.amount").value(3000))
                .andExpect(jsonPath("$.spentOn").value(today().toString()))
                .andExpect(jsonPath("$.memo").value(""))
                .andExpect(jsonPath("$.version").value(0))
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);

        mockMvc.perform(postJson(path, bearer, key, body))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(header().string(HttpHeaders.LOCATION, created));
        mockMvc.perform(postJson(path, bearer, key, body.replace("3000", "4000")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM expenses WHERE trip_id = ?", Long.class, tripId));

        mockMvc.perform(get(created).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""));
    }

    @Test
    void createExpenseRejectsFutureDatesForeignPlacesAndCompletedTrips() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(3));
        long removedPlace = insertPlace(tripId, "removed", null);
        jdbcTemplate.update("UPDATE trip_places SET removed_at = NOW() WHERE id = ?", removedPlace);
        long otherTrip = insertTrip(userId, today(), today());
        long otherPlace = insertPlace(otherTrip, "other", null);
        String path = "/api/v1/trips/" + tripId + "/expenses";

        mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\""
                                + today().plusDays(1) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXPENSE_DATE_IN_FUTURE"));
        mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":\"" + removedPlace + "\",\"category\":\"food\",\"amount\":1,\"spentOn\":\""
                                + today() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TRIP_PLACE"));
        mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":\"" + otherPlace + "\",\"category\":\"food\",\"amount\":1,\"spentOn\":\""
                                + today() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TRIP_PLACE"));
        mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"category\":\"bad\",\"amount\":0,\"spentOn\":\"2026-13-01\",\"memo\":5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors", hasSize(5)))
                .andExpect(jsonPath("$.errors[0].field").value("tripPlaceId"))
                .andExpect(jsonPath("$.errors[0].code").value("REQUIRED"));
        mockMvc.perform(postJson(path, otherBearer, newKey(),
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\"" + today() + "\"}"))
                .andExpect(status().isNotFound());

        // 여행 기간 밖(과거) 날짜는 허용한다.
        mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\""
                                + today().minusDays(30) + "\",\"memo\":null}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.memo").value(""));

        jdbcTemplate.update("UPDATE trips SET completed_at = NOW() WHERE id = ?", tripId);
        mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":1,\"spentOn\":\"" + today() + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
    }

    @Test
    void listExpensesFiltersSortsAndPages() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(3), today());
        long placeId = insertPlace(tripId, "Namsan Tower", null);
        long older = insertExpense(tripId, placeId, "admission", 1_000, today().minusDays(2));
        long newer = insertExpense(tripId, null, "food", 2_000, today());
        long newest = insertExpense(tripId, null, "cafe", 3_000, today());
        jdbcTemplate.update("UPDATE expenses SET memo = 'Latte' WHERE id = ?", newest);
        long deleted = insertExpense(tripId, null, "food", 9_000, today());
        jdbcTemplate.update("UPDATE expenses SET deleted_at = NOW(3) WHERE id = ?", deleted);
        String path = "/api/v1/trips/" + tripId + "/expenses";

        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(newest)))
                .andExpect(jsonPath("$.items[1].id").value(Long.toString(newer)))
                .andExpect(jsonPath("$.items[2].id").value(Long.toString(older)));
        mockMvc.perform(get(path).param("size", "2").param("page", "1").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.totalPages").value(2));
        mockMvc.perform(get(path).param("category", "food").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(newer)));
        mockMvc.perform(get(path).param("from", today().minusDays(2).toString())
                        .param("to", today().minusDays(1).toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(older)));
        mockMvc.perform(get(path).param("keyword", " namsan ").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(older)));
        mockMvc.perform(get(path).param("keyword", "LATTE").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(newest)));
        mockMvc.perform(get(path).param("size", "101").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PAGE"));
        mockMvc.perform(get(path).param("category", "nope").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(path + "/" + deleted).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
    }

    @Test
    void updateAndDeleteUseExpenseVersion() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long placeId = insertPlace(tripId, "P", null);
        long expenseId = insertExpense(tripId, null, "food", 1_000, today());
        String path = "/api/v1/trips/" + tripId + "/expenses/" + expenseId;

        mockMvc.perform(patchJson(path, bearer, null, "{\"amount\":2000}"))
                .andExpect(status().isPreconditionRequired());
        mockMvc.perform(patchJson(path, bearer, "\"3\"", "{\"amount\":2000}"))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mockMvc.perform(patchJson(path, otherBearer, "\"0\"", "{\"amount\":2000}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(patchJson(path, bearer, "\"0\"", "{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(patchJson(path, bearer, "\"0\"", "{\"spentOn\":\"" + today().plusDays(1) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXPENSE_DATE_IN_FUTURE"));
        mockMvc.perform(patchJson(path, bearer, "\"0\"", "{\"amount\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("amount"));

        mockMvc.perform(patchJson(path, bearer, "\"0\"",
                        "{\"amount\":2500,\"tripPlaceId\":\"" + placeId + "\",\"memo\":\"dinner\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
                .andExpect(jsonPath("$.amount").value(2500))
                .andExpect(jsonPath("$.tripPlaceId").value(Long.toString(placeId)))
                .andExpect(jsonPath("$.category").value("food"))
                .andExpect(jsonPath("$.memo").value("dinner"))
                .andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(patchJson(path, bearer, "\"1\"", "{\"tripPlaceId\":null,\"memo\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tripPlaceId").isEmpty())
                .andExpect(jsonPath("$.memo").value(""))
                .andExpect(jsonPath("$.version").value(2));

        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isPreconditionRequired());
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "\"1\""))
                .andExpect(status().isPreconditionFailed());
        jdbcTemplate.update("UPDATE trips SET completed_at = NOW() WHERE id = ?", tripId);
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "\"2\""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
        jdbcTemplate.update("UPDATE trips SET completed_at = NULL WHERE id = ?", tripId);
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "\"2\""))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(path).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, "\"3\""))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/budget").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.spent").value(0));
    }

    @Test
    void expenseKeepsPlaceNameSnapshotAfterPlaceRemoval() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long gyeongbok = insertPlace(tripId, "Gyeongbokgung", null);
        long namsan = insertPlace(tripId, "Namsan Tower", null);
        String path = "/api/v1/trips/" + tripId + "/expenses";

        String created = mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":\"" + gyeongbok + "\",\"category\":\"admission\",\"amount\":3000,"
                                + "\"spentOn\":\"" + today() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.placeName").value("Gyeongbokgung"))
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":null,\"category\":\"transport\",\"amount\":1500,"
                                + "\"spentOn\":\"" + today() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.placeName").isEmpty());

        // 장소를 제거해도 소비 응답과 키워드 검색에 이름이 남는다.
        mockMvc.perform(delete("/api/v1/trips/" + tripId + "/places/" + gyeongbok)
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header(HttpHeaders.IF_MATCH, quoted(tripVersion(tripId))))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(created).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.tripPlaceId").value(Long.toString(gyeongbok)))
                .andExpect(jsonPath("$.placeName").value("Gyeongbokgung"));
        mockMvc.perform(get(path).param("keyword", "gyeongbok").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].placeName").value("Gyeongbokgung"));

        // 장소 없이 바꾸지 않은 수정은 스냅샷을 유지하고, 장소를 바꾸면 새 이름, null이면 null.
        mockMvc.perform(patchJson(created, bearer, "\"0\"", "{\"amount\":3500}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.placeName").value("Gyeongbokgung"));
        mockMvc.perform(patchJson(created, bearer, "\"1\"", "{\"tripPlaceId\":\"" + namsan + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.placeName").value("Namsan Tower"));
        mockMvc.perform(patchJson(created, bearer, "\"2\"", "{\"tripPlaceId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tripPlaceId").isEmpty())
                .andExpect(jsonPath("$.placeName").isEmpty());
    }

    @Test
    void manualExpenseHasNullMerchantNameInEveryResponse() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String path = "/api/v1/trips/" + tripId + "/expenses";

        String created = mockMvc.perform(postJson(path, bearer, newKey(),
                        "{\"tripPlaceId\":null,\"category\":\"food\",\"amount\":3000,\"spentOn\":\"" + today() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$", hasEntry("merchantName", null)))
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        mockMvc.perform(get(created).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$", hasEntry("merchantName", null)));
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.items[0]", hasEntry("merchantName", null)));
        mockMvc.perform(patchJson(created, bearer, "\"0\"", "{\"amount\":3500}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasEntry("merchantName", null)));
    }

    @Test
    void deletedTripHidesExpenses() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today());
        long expenseId = insertExpense(tripId, null, "food", 1_000, today());
        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW(3) WHERE id = ?", tripId);

        mockMvc.perform(get("/api/v1/trips/" + tripId + "/expenses").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/expenses/" + expenseId)
                        .header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private static MockHttpServletRequestBuilder postJson(String path, String auth, String key, String body) {
        MockHttpServletRequestBuilder builder = post(path)
                .header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return key == null ? builder : builder.header("Idempotency-Key", key);
    }

    private static MockHttpServletRequestBuilder patchJson(String path, String auth, String ifMatch, String body) {
        MockHttpServletRequestBuilder builder = patch(path)
                .header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return ifMatch == null ? builder : builder.header(HttpHeaders.IF_MATCH, ifMatch);
    }
}
