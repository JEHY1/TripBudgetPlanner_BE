package com.ssafy.planner.dto;

import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.model.TransportNodeRecord;

public record TransportNodeResponse(String id, TransportMode mode, String name, String cityName) {
    public static TransportNodeResponse of(TransportNodeRecord node) {
        return new TransportNodeResponse(Long.toString(node.id()), node.mode(), node.name(), node.cityName());
    }
}
