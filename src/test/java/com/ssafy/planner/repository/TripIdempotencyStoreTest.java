package com.ssafy.planner.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class TripIdempotencyStoreTest {
    @Test
    void buildsResourceLocationForExpiredResults() {
        assertEquals("/api/v1/trips/12",
                TripIdempotencyStore.resourceLocation("trip.create:user:3", "trip", "12"));
        assertEquals("/api/v1/trips/12/places/7",
                TripIdempotencyStore.resourceLocation("trip.place.add:trip:12", "trip_place", "7"));
        assertNull(TripIdempotencyStore.resourceLocation("trip.create:user:3", null, null));
        assertEquals("/api/v1/trips/12/expenses/9",
                TripIdempotencyStore.resourceLocation("expense.create:trip:12", "expense", "9"));
        assertEquals("/api/v1/trips/12/expenses/9",
                TripIdempotencyStore.resourceLocation("receipt.confirm:trip:12:receipt:4", "expense", "9"));
        assertEquals("/api/v1/trips/12/receipts/4",
                TripIdempotencyStore.resourceLocation("receipt.upload:trip:12", "receipt", "4"));
        assertEquals("expense", TripIdempotencyStore.resourceTypeOf("expense.create:trip:12"));
        assertNull(TripIdempotencyStore.resourceTypeOf("unknown:trip:12"));
    }
}
