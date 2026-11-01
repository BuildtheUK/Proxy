package org.btuk.proxy.database.dto;

import java.sql.Timestamp;

public record WaypointPointDTO(
        int id,
        String name,
        int coordinateId,
        String server,
        String world,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        boolean enabled,
        Timestamp createdAt
) {}
