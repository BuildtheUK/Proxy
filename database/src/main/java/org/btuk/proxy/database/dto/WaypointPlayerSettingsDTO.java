package org.btuk.proxy.database.dto;

public record WaypointPlayerSettingsDTO(
        String playerUuid,
        boolean remindersEnabled,
        String measurementUnit
) {}
