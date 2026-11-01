package org.btuk.proxy.database.dto;

import java.sql.Timestamp;

public record WaypointLeaderboardEntryDTO(
        int rank,
        String playerUuid,
        String playerName,
        int guessCount,
        long activeTimeMs,
        Timestamp finishedAt,
        double score
) {}
