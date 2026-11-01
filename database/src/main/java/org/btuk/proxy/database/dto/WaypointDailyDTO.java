package org.btuk.proxy.database.dto;

import java.sql.Date;
import java.sql.Timestamp;

public record WaypointDailyDTO(
        Date date,
        int startPointId,
        int targetPointId,
        Timestamp createdAt
) {}
