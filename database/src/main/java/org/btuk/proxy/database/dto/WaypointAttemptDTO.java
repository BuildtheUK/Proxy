package org.btuk.proxy.database.dto;

import java.sql.Date;
import java.sql.Timestamp;

public record WaypointAttemptDTO(
        long id,
        String playerUuid,
        Date date,
        int startPointId,
        int targetPointId,
        int guessCount,
        long activeTimeMs,
        String status,
        Timestamp startedAt,
        Timestamp finishedAt,
        Double finalDistance,
        Double previousDistance,
        Timestamp lastActiveAt,
        Double score
) {}
