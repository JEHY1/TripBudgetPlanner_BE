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
    }
}
