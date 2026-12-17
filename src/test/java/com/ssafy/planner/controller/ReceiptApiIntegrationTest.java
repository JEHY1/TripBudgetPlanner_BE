package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class ReceiptApiIntegrationTest extends ApiIntegrationTestSupport {

    @Test
    void uploadValidatesFilesAndIsIdempotent() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String path = "/api/v1/trips/" + tripId + "/receipts";
        byte[] png = image("png", 0);

        mockMvc.perform(upload(path, bearer, null, file("image/png", png)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mockMvc.perform(upload(path, bearer, newKey(), file("text/plain", "hello".getBytes())))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        mockMvc.perform(upload(path, bearer, newKey(), file("image/jpeg", png)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IMAGE"));
        mockMvc.perform(upload(path, bearer, newKey(), file("image/png", new byte[] {(byte) 0x89, 'P', 'N', 'G'})))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_IMAGE"));
        byte[] tooLarge = new byte[10 * 1024 * 1024 + 1];
        mockMvc.perform(upload(path, bearer, newKey(), file("image/png", tooLarge)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));
        mockMvc.perform(upload(path, otherBearer, newKey(), file("image/png", png)))
                .andExpect(status().isNotFound());

        String key = newKey();
        String location = mockMvc.perform(upload(path, bearer, key, file("image/png", png)))
                .andExpect(status().isAccepted())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                .andExpect(header().string(HttpHeaders.LOCATION, startsWith(path + "/")))
                .andExpect(jsonPath("$.tripId").value(Long.toString(tripId)))
                .andExpect(jsonPath("$.status").value("UPLOADED"))
                .andExpect(jsonPath("$.uploadedAt").isNotEmpty())
                .andExpect(jsonPath("$.pollAfterSeconds").value(2))
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        mockMvc.perform(upload(path, bearer, key, file("image/png", png)))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(header().string(HttpHeaders.LOCATION, location))
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"));
        mockMvc.perform(upload(path, bearer, key, file("image/png", image("png", 1))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM receipts WHERE trip_id = ?", Long.class, tripId));

        awaitStatus(location, "REVIEW_REQUIRED");
        mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.expenseId").isEmpty())
                .andExpect(jsonPath("$.processedAt").isNotEmpty())
                .andExpect(jsonPath("$.merchantName").isEmpty())
                .andExpect(jsonPath("$.totalAmount").isEmpty())
                .andExpect(jsonPath("$.possibleDuplicate").value(false));

        String second = mockMvc.perform(upload(path, bearer, newKey(), file("image/png", png)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        mockMvc.perform(get(second).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.possibleDuplicate").value(true));
        mockMvc.perform(get(second).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
    }

    @Test
    void confirmCreatesExactlyOneLinkedExpense() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        long placeId = insertPlace(tripId, "Market", null);
        String location = uploadReady(tripId);
        String confirm = location + "/confirm";
        String body = "{\"amount\":24000,\"spentOn\":\"" + today() + "\",\"category\":\"food\",\"tripPlaceId\":\""
                + placeId + "\",\"memo\":\"영수증 기록\",\"merchantName\":\"예시 상점\"}";

        mockMvc.perform(postJson(confirm, bearer, newKey(), "{\"amount\":0,\"category\":\"food\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(postJson(confirm, bearer, newKey(), body.replace(today().toString(), today().plusDays(1).toString())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXPENSE_DATE_IN_FUTURE"));

        String key = newKey();
        String expenseId = com.jayway.jsonpath.JsonPath.read(
                mockMvc.perform(postJson(confirm, bearer, key, body))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.receipt.status").value("CONFIRMED"))
                        .andExpect(jsonPath("$.receipt.merchantName").value("예시 상점"))
                        .andExpect(jsonPath("$.receipt.confirmedAt").isNotEmpty())
                        .andExpect(jsonPath("$.expense.amount").value(24000))
                        .andExpect(jsonPath("$.expense.tripPlaceId").value(Long.toString(placeId)))
                        .andExpect(jsonPath("$.expense.memo").value("영수증 기록"))
                        .andReturn().getResponse().getContentAsString(),
                "$.expense.id");
        mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.expenseId").value(expenseId));
        mockMvc.perform(get("/api/v1/trips/" + tripId + "/expenses/" + expenseId).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.receiptId").value(location.substring(location.lastIndexOf('/') + 1)));

        mockMvc.perform(postJson(confirm, bearer, key, body))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "true"));
        mockMvc.perform(postJson(confirm, bearer, newKey(), body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECEIPT_ALREADY_CONFIRMED"))
                .andExpect(jsonPath("$.expenseId").value(expenseId));
        mockMvc.perform(delete(location).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECEIPT_ALREADY_CONFIRMED"))
                .andExpect(jsonPath("$.expenseId").value(expenseId));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM expenses WHERE trip_id = ?", Long.class, tripId));
        mockMvc.perform(post(location + "/retry").header(HttpHeaders.AUTHORIZATION, bearer).header("Idempotency-Key", newKey()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECEIPT_NOT_RETRYABLE"));
    }

    @Test
    void confirmRequiresReviewStateAndOpenTrip() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        String location = uploadReady(tripId);
        long receiptId = Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
        String body = "{\"amount\":1000,\"spentOn\":\"" + today() + "\",\"category\":\"etc\",\"tripPlaceId\":null}";

        jdbcTemplate.update("UPDATE receipts SET status = 'FAILED' WHERE id = ?", receiptId);
        mockMvc.perform(postJson(location + "/confirm", bearer, newKey(), body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECEIPT_NOT_READY"));

        mockMvc.perform(post(location + "/retry").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mockMvc.perform(post(location + "/retry").header(HttpHeaders.AUTHORIZATION, bearer).header("Idempotency-Key", newKey()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PROCESSING"));
        awaitStatus(location, "REVIEW_REQUIRED");

        jdbcTemplate.update("UPDATE trips SET completed_at = NOW() WHERE id = ?", tripId);
        mockMvc.perform(postJson(location + "/confirm", bearer, newKey(), body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
        mockMvc.perform(upload("/api/v1/trips/" + tripId + "/receipts", bearer, newKey(), file("image/png", image("png", 3))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRIP_COMPLETED"));
    }

    @Test
    void imageIsPrivateAndCanBeDeletedOrCancelled() throws Exception {
        long tripId = insertTrip(userId, today().minusDays(1), today().plusDays(1));
        byte[] jpeg = image("jpg", 5);
        String location = mockMvc.perform(upload("/api/v1/trips/" + tripId + "/receipts", bearer, newKey(),
                        file("image/jpeg", jpeg)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);

        mockMvc.perform(get(location + "/image").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-store"))
                .andExpect(content().contentType("image/jpeg"))
                .andExpect(content().bytes(jpeg));
        mockMvc.perform(get(location + "/image").header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete(location + "/image").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(location + "/image").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(location + "/image").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("RECEIPT_IMAGE_EXPIRED"));

        String other = uploadReady(tripId);
        mockMvc.perform(delete(other).header(HttpHeaders.AUTHORIZATION, otherBearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete(other).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(other).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        mockMvc.perform(get(other).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.imageDeletedAt").isNotEmpty());
        mockMvc.perform(get(other + "/image").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isGone());

        jdbcTemplate.update("UPDATE trips SET deleted_at = NOW(3) WHERE id = ?", tripId);
        mockMvc.perform(get(other).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNotFound());
    }

    private String uploadReady(long tripId) throws Exception {
        String location = mockMvc.perform(upload("/api/v1/trips/" + tripId + "/receipts", bearer, newKey(),
                        file("image/png", image("png", (int) (Math.random() * 1000) + 10))))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        awaitStatus(location, "REVIEW_REQUIRED");
        return location;
    }

    private void awaitStatus(String location, String expected) throws Exception {
        String actual = null;
        for (int attempt = 0; attempt < 50; attempt++) {
            actual = com.jayway.jsonpath.JsonPath.read(
                    mockMvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, bearer))
                            .andReturn().getResponse().getContentAsString(),
                    "$.status");
            if (expected.equals(actual)) {
                return;
            }
            Thread.sleep(100);
        }
        assertTrue(false, "receipt status was " + actual);
    }

    private static byte[] image(String format, int seed) throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, seed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    private static MockMultipartFile file(String contentType, byte[] bytes) {
        return new MockMultipartFile("file", "receipt", contentType, bytes);
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private static org.springframework.test.web.servlet.RequestBuilder upload(String path, String auth, String key, MockMultipartFile file) {
        var builder = multipart(path).file(file);
        builder.header(HttpHeaders.AUTHORIZATION, auth);
        return key == null ? builder : builder.header("Idempotency-Key", key);
    }

    private static MockHttpServletRequestBuilder postJson(String path, String auth, String key, String body) {
        return post(path)
                .header(HttpHeaders.AUTHORIZATION, auth)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }
}
