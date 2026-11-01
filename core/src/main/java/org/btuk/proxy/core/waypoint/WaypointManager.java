package org.btuk.proxy.core.waypoint;

import lombok.Getter;
import lombok.extern.java.Log;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.btuk.geography.Coordinate;
import org.btuk.geography.CoordinateConverter;
import org.btuk.geography.MinecraftCoordinate;
import org.btuk.geography.projection.OutOfProjectionBoundsException;
import org.btuk.network.lib.dto.DirectMessage;
import org.btuk.network.lib.dto.SwitchServerEvent;
import org.btuk.network.lib.dto.WaypointHologramRequest;
import org.btuk.network.lib.dto.WaypointHologramUpdateEvent;
import org.btuk.network.lib.dto.WaypointLocationRequest;
import org.btuk.network.lib.dto.WaypointLocationResponse;
import org.btuk.network.lib.dto.WaypointTeleportEvent;
import org.btuk.network.lib.enums.ChatChannels;
import org.btuk.network.lib.utils.ChatUtils;
import org.btuk.proxy.core.chat.ChatHandler;
import org.btuk.proxy.core.config.Config;
import org.btuk.proxy.core.scheduler.Scheduler;
import org.btuk.proxy.core.user.CoreUserManager;
import org.btuk.proxy.core.user.User;
import org.btuk.proxy.database.dto.WaypointAttemptDTO;
import org.btuk.proxy.database.dto.WaypointDailyDTO;
import org.btuk.proxy.database.dto.WaypointLeaderboardEntryDTO;
import org.btuk.proxy.database.dto.WaypointPlayerSettingsDTO;
import org.btuk.proxy.database.dto.WaypointPointDTO;
import org.btuk.proxy.database.sql.GlobalSQL;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.btuk.proxy.core.utils.Constants.SERVER_SENDER;

@Log
public class WaypointManager {

    private final GlobalSQL globalSQL;
    private final Config config;
    private final CoreUserManager userManager;
    private final ChatHandler chatHandler;
    private final Scheduler scheduler;

    @Getter
    private boolean enabled;
    private double winRadiusMetres;
    private String dailyResetTime;
    private boolean enableHints;
    private boolean loginReminder;

    private static final double MIN_DAILY_DISTANCE_METRES = 100_000.0; // 100 km

    // Lobby hologram settings
    private boolean hologramEnabled;
    private String hologramServer;
    private String hologramWorld;
    private double hologramX;
    private double hologramY;
    private double hologramZ;

    // Hot cache for today's attempts: UUID -> WaypointAttemptDTO
    private final Map<UUID, WaypointAttemptDTO> activeAttempts = new ConcurrentHashMap<>();

    // Pending admin add requests: UUID -> pending point metadata
    private final Map<UUID, PendingAddPoint> pendingAddPoints = new ConcurrentHashMap<>();

    public record PendingAddPoint(String name, long timestamp) {}

    public WaypointManager(GlobalSQL globalSQL, Config config, CoreUserManager userManager, ChatHandler chatHandler, Scheduler scheduler) {
        this.globalSQL = globalSQL;
        this.config = config;
        this.userManager = userManager;
        this.chatHandler = chatHandler;
        this.scheduler = scheduler;

        loadConfig();
    }

    public void start() {
        if (!enabled) {
            log.info("Waypoint system is disabled in config.");
            return;
        }

        // Clean up any stale active/paused attempts from previous days
        abandonStaleAttempts();

        // Ensure today's daily challenge exists
        getOrCreateDailyWaypoint(LocalDate.now(ZoneOffset.UTC));

        // Schedule periodic task to check for daily reset and update holograms (every 1 minute)
        scheduler.createRepeatingTask(() -> {
            try {
                LocalDate today = LocalDate.now(ZoneOffset.UTC);
                abandonStaleAttempts();
                getOrCreateDailyWaypoint(today);
                updateLobbyHologram();
            } catch (Exception e) {
                log.severe("Error in WaypointManager scheduled task: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.MINUTES);

        // Initial hologram update after startup
        scheduler.createDelayedTask(this::updateLobbyHologram, 5, TimeUnit.SECONDS);

        log.info("WaypointManager started successfully.");
    }

    public void loadConfig() {
        this.enabled = config.getBoolean("waypoint.enabled", true);
        this.winRadiusMetres = config.getDouble("waypoint.win-radius-metres", 10.0);
        this.dailyResetTime = config.getString("waypoint.daily-reset-time", "00:00");
        this.enableHints = config.getBoolean("waypoint.enable-hints", true);
        this.loginReminder = config.getBoolean("waypoint.login-reminder", true);

        this.hologramEnabled = config.getBoolean("waypoint.lobby-hologram.enabled", true);
        this.hologramServer = config.getString("waypoint.lobby-hologram.server", "Lobby");
        this.hologramWorld = config.getString("waypoint.lobby-hologram.world", "Lobby");
        this.hologramX = config.getDouble("waypoint.lobby-hologram.x", 100.5);
        this.hologramY = config.getDouble("waypoint.lobby-hologram.y", 69.0);
        this.hologramZ = config.getDouble("waypoint.lobby-hologram.z", 100.5);
    }

    private void abandonStaleAttempts() {
        try {
            globalSQL.update("UPDATE waypoint_attempts SET status = 'ABANDONED' WHERE date < CURDATE() AND status IN ('ACTIVE', 'PAUSED');");
        } catch (Exception e) {
            log.warning("Failed to abandon stale waypoint attempts: " + e.getMessage());
        }
    }

    public Date getTodayDate() {
        return Date.valueOf(LocalDate.now(ZoneOffset.UTC));
    }

    public WaypointDailyDTO getOrCreateDailyWaypoint(LocalDate localDate) {
        Date sqlDate = Date.valueOf(localDate);
        WaypointDailyDTO daily = globalSQL.getDailyWaypoint(sqlDate);
        if (daily != null) {
            return daily;
        }

        return generateDailyWaypoint(localDate);
    }

    /**
     * Generates a daily pair (A -> B) adhering to:
     * 1. A and B not same as past 7 days (as start or target)
     * 2. B not reused in at least 1 month
     * 3. (A, B) combination unique for the last 3 months
     */
    public synchronized WaypointDailyDTO generateDailyWaypoint(LocalDate localDate) {
        Date sqlDate = Date.valueOf(localDate);
        WaypointDailyDTO existing = globalSQL.getDailyWaypoint(sqlDate);
        if (existing != null) {
            return existing;
        }

        List<WaypointPointDTO> allPoints = globalSQL.getAllWaypointPoints(true);
        if (allPoints.size() < 2) {
            log.warning("Cannot generate daily waypoint: Need at least 2 enabled points, found " + allPoints.size());
            return null;
        }

        List<WaypointDailyDTO> recentDailies = globalSQL.getRecentDailyWaypoints(90);

        LocalDate sevenDaysAgo = localDate.minusDays(7);
        LocalDate oneMonthAgo = localDate.minusDays(30);
        LocalDate threeMonthsAgo = localDate.minusDays(90);

        Set<Integer> usedInLast7Days = new HashSet<>();
        Set<Integer> targetUsedInLastMonth = new HashSet<>();
        Set<String> pairsUsedInLast3Months = new HashSet<>();

        for (WaypointDailyDTO entry : recentDailies) {
            LocalDate entryDate = entry.date().toLocalDate();
            if (!entryDate.isBefore(sevenDaysAgo) && entryDate.isBefore(localDate)) {
                usedInLast7Days.add(entry.startPointId());
                usedInLast7Days.add(entry.targetPointId());
            }
            if (!entryDate.isBefore(oneMonthAgo) && entryDate.isBefore(localDate)) {
                targetUsedInLastMonth.add(entry.targetPointId());
            }
            if (!entryDate.isBefore(threeMonthsAgo) && entryDate.isBefore(localDate)) {
                pairsUsedInLast3Months.add(entry.startPointId() + "-" + entry.targetPointId());
            }
        }

        record PointWithCoord(WaypointPointDTO point, Coordinate coord) {}
        List<PointWithCoord> points = new ArrayList<>(allPoints.size());
        for (WaypointPointDTO p : allPoints) {
            try {
                Coordinate coord = CoordinateConverter.toRealLife(new MinecraftCoordinate(p.x(), p.z()));
                points.add(new PointWithCoord(p, coord));
            } catch (OutOfProjectionBoundsException e) {
                log.warning("Waypoint point " + p.id() + " (" + p.name() + ") is out of projection bounds.");
            }
        }

        if (points.size() < 2) {
            log.warning("Cannot generate daily waypoint: Need at least 2 valid points in projection, found " + points.size());
            return null;
        }

        record CandidatePair(WaypointPointDTO start, WaypointPointDTO target) {}

        // Seeded RNG for deterministic selection per date
        long seed = localDate.toEpochDay() * 31L + 17L;
        Random random = new Random(seed);

        // Pre-filter candidate starts and targets for strict mode
        List<PointWithCoord> strictStarts = new ArrayList<>();
        List<PointWithCoord> strictTargets = new ArrayList<>();
        for (PointWithCoord pwc : points) {
            int id = pwc.point.id();
            if (!usedInLast7Days.contains(id)) {
                strictStarts.add(pwc);
                if (!targetUsedInLastMonth.contains(id)) {
                    strictTargets.add(pwc);
                }
            }
        }

        CandidatePair selected = null;
        int count = 0;

        // Tier 1: Strict constraints (7 days uniqueness, 30 days target, 90 days pair, >= 100km distance)
        for (PointWithCoord start : strictStarts) {
            for (PointWithCoord target : strictTargets) {
                if (start.point.id() == target.point.id()) continue;
                if (pairsUsedInLast3Months.contains(start.point.id() + "-" + target.point.id())) {
                    continue;
                }
                if (start.coord.distanceTo(target.coord) < MIN_DAILY_DISTANCE_METRES) {
                    continue;
                }

                count++;
                if (random.nextInt(count) == 0) {
                    selected = new CandidatePair(start.point, target.point);
                }
            }
        }

        // Tier 2: Relax 30-day target & 90-day pair constraints (keep 7-day rule and min distance)
        if (selected == null) {
            log.warning("No waypoint pairs satisfy all strict constraints for " + localDate + ". Relaxing constraints.");
            count = 0;
            for (PointWithCoord start : strictStarts) {
                for (PointWithCoord target : strictStarts) {
                    if (start.point.id() == target.point.id()) continue;
                    if (start.coord.distanceTo(target.coord) < MIN_DAILY_DISTANCE_METRES) continue;

                    count++;
                    if (random.nextInt(count) == 0) {
                        selected = new CandidatePair(start.point, target.point);
                    }
                }
            }
        }

        // Tier 3: Relax 7-day constraint (keep min distance)
        if (selected == null) {
            count = 0;
            for (PointWithCoord start : points) {
                for (PointWithCoord target : points) {
                    if (start.point.id() == target.point.id()) continue;
                    if (start.coord.distanceTo(target.coord) < MIN_DAILY_DISTANCE_METRES) continue;

                    count++;
                    if (random.nextInt(count) == 0) {
                        selected = new CandidatePair(start.point, target.point);
                    }
                }
            }
        }

        // Tier 4: Absolute fallback (any start != target)
        if (selected == null) {
            count = 0;
            for (PointWithCoord start : points) {
                for (PointWithCoord target : points) {
                    if (start.point.id() == target.point.id()) continue;

                    count++;
                    if (random.nextInt(count) == 0) {
                        selected = new CandidatePair(start.point, target.point);
                    }
                }
            }
        }

        if (selected == null) {
            log.severe("Failed to find any candidate waypoint pairs.");
            return null;
        }

        globalSQL.setDailyWaypoint(sqlDate, selected.start.id(), selected.target.id());
        log.info("Generated daily waypoint challenge for " + localDate + ": Start=" + selected.start.name() + " (ID " + selected.start.id() + "), Target=" + selected.target.name() + " (ID " + selected.target.id() + ")");

        return globalSQL.getDailyWaypoint(sqlDate);
    }

    public WaypointAttemptDTO getOrLoadAttempt(UUID uuid, Date date) {
        WaypointAttemptDTO cached = activeAttempts.get(uuid);
        if (cached != null && cached.date().equals(date)) {
            return cached;
        }

        WaypointAttemptDTO dbAttempt = globalSQL.getWaypointAttempt(uuid.toString(), date);
        if (dbAttempt != null) {
            activeAttempts.put(uuid, dbAttempt);
            return dbAttempt;
        }

        return null;
    }

    public void handlePlayerConnect(UUID uuid, String name) {
        if (!enabled) return;

        Date today = getTodayDate();
        WaypointAttemptDTO attempt = getOrLoadAttempt(uuid, today);

        if (attempt != null && "PAUSED".equalsIgnoreCase(attempt.status())) {
            long now = System.currentTimeMillis();
            WaypointAttemptDTO resumed = new WaypointAttemptDTO(
                    attempt.id(), attempt.playerUuid(), attempt.date(), attempt.startPointId(), attempt.targetPointId(),
                    attempt.guessCount(), attempt.activeTimeMs(), "ACTIVE", attempt.startedAt(), attempt.finishedAt(),
                    attempt.finalDistance(), attempt.previousDistance(), new Timestamp(now), attempt.score()
            );
            globalSQL.updateWaypointAttempt(resumed);
            activeAttempts.put(uuid, resumed);

            scheduler.createDelayedTask(() -> {
                User user = userManager.getUserByUuid(uuid.toString());
                if (user != null) {
                    sendMessage(user, ChatUtils.success("Your Waypoint challenge has resumed! Use /waypoint guess to continue."));
                }
            }, 3, TimeUnit.SECONDS);
        } else if (attempt == null && loginReminder) {
            WaypointPlayerSettingsDTO settings = globalSQL.getWaypointPlayerSettings(uuid.toString());
            boolean remindersEnabled = settings == null || settings.remindersEnabled();

            if (remindersEnabled) {
                scheduler.createDelayedTask(() -> {
                    User user = userManager.getUserByUuid(uuid.toString());
                    if (user != null) {
                        sendMessage(user, ChatUtils.line("Today's Waypoint challenge is available. Type ")
                                .append(Component.text("/waypoint start", NamedTextColor.YELLOW, TextDecoration.BOLD))
                                .append(ChatUtils.line(" to begin.")));
                    }
                }, 4, TimeUnit.SECONDS);
            }
        }
    }

    public void handlePlayerDisconnect(UUID uuid) {
        if (!enabled) return;

        Date today = getTodayDate();
        WaypointAttemptDTO attempt = getOrLoadAttempt(uuid, today);

        if (attempt != null && "ACTIVE".equalsIgnoreCase(attempt.status())) {
            long now = System.currentTimeMillis();
            long elapsed = attempt.lastActiveAt() != null ? (now - attempt.lastActiveAt().getTime()) : 0;
            long totalActive = attempt.activeTimeMs() + Math.max(0, elapsed);

            WaypointAttemptDTO paused = new WaypointAttemptDTO(
                    attempt.id(), attempt.playerUuid(), attempt.date(), attempt.startPointId(), attempt.targetPointId(),
                    attempt.guessCount(), totalActive, "PAUSED", attempt.startedAt(), attempt.finishedAt(),
                    attempt.finalDistance(), attempt.previousDistance(), new Timestamp(now), attempt.score()
            );
            globalSQL.updateWaypointAttempt(paused);
            activeAttempts.put(uuid, paused);
        }
    }

    public void startChallenge(User user) {
        if (!enabled) {
            sendMessage(user, ChatUtils.error("The Waypoint minigame is currently disabled."));
            return;
        }

        UUID uuid = UUID.fromString(user.getUuid());
        Date today = getTodayDate();
        WaypointAttemptDTO attempt = getOrLoadAttempt(uuid, today);

        if (attempt != null) {
            switch (attempt.status().toUpperCase()) {
                case "COMPLETED" -> {
                    sendMessage(user, ChatUtils.error("You have already completed today's Waypoint challenge!"));
                    return;
                }
                case "ABANDONED" -> {
                    sendMessage(user, ChatUtils.error("You have already abandoned today's challenge. Come back tomorrow!"));
                    return;
                }
                case "ACTIVE", "PAUSED" -> {
                    sendMessage(user, ChatUtils.error("You already have an active challenge! Use /waypoint guess to submit your position."));
                    return;
                }
            }
        }

        WaypointDailyDTO daily = getOrCreateDailyWaypoint(LocalDate.now(ZoneOffset.UTC));
        if (daily == null) {
            sendMessage(user, ChatUtils.error("No daily Waypoint challenge is currently configured. Please contact an admin."));
            return;
        }

        WaypointPointDTO startPoint = globalSQL.getWaypointPoint(daily.startPointId());
        WaypointPointDTO targetPoint = globalSQL.getWaypointPoint(daily.targetPointId());

        if (startPoint == null || targetPoint == null || !startPoint.enabled() || !targetPoint.enabled()) {
            sendMessage(user, ChatUtils.error("Today's challenge points are currently unavailable. Please contact an admin."));
            return;
        }

        long now = System.currentTimeMillis();
        Timestamp nowTs = new Timestamp(now);
        boolean created = globalSQL.createWaypointAttempt(user.getUuid(), today, startPoint.id(), targetPoint.id(), nowTs);
        if (!created) {
            sendMessage(user, ChatUtils.error("Failed to start Waypoint challenge. Please try again."));
            return;
        }

        WaypointAttemptDTO newAttempt = globalSQL.getWaypointAttempt(user.getUuid(), today);
        if (newAttempt != null) {
            activeAttempts.put(uuid, newAttempt);
        }

        // Calculate initial distance
        String unit = getPlayerMeasurementUnit(user.getUuid());
        double initialDistance = calculateDistance(startPoint, targetPoint);
        if (initialDistance < 0.0) {
            initialDistance = 0.0;
            log.warning("Start or Target point is out of projection bounds for daily challenge " + today);
        }

        // Teleport player to start point
        teleportPlayerToPoint(user, startPoint);

        sendMessage(user, ChatUtils.title("Waypoint Challenge Started!"));
        sendMessage(user, ChatUtils.line("You have been teleported to the start point."));
        if (initialDistance > 0.0) {
            sendMessage(user, ChatUtils.line("Target distance: ").append(Component.text(formatDistance(initialDistance, unit), NamedTextColor.AQUA, TextDecoration.BOLD)));
        }
        sendMessage(user, ChatUtils.greyText("Navigate to the target using /warp, etc. Use /guess to check your distance."));
    }

    public void submitGuess(User user) {
        if (!enabled) {
            sendMessage(user, ChatUtils.error("The Waypoint minigame is currently disabled."));
            return;
        }

        UUID uuid = UUID.fromString(user.getUuid());
        Date today = getTodayDate();
        WaypointAttemptDTO attempt = getOrLoadAttempt(uuid, today);

        if (attempt == null) {
            sendMessage(user, ChatUtils.error("You haven't started today's challenge yet. Type /waypoint start to begin!"));
            return;
        }

        if ("COMPLETED".equalsIgnoreCase(attempt.status())) {
            sendMessage(user, ChatUtils.error("You have already completed today's Waypoint challenge!"));
            return;
        }

        if ("ABANDONED".equalsIgnoreCase(attempt.status())) {
            sendMessage(user, ChatUtils.error("You have already abandoned today's challenge. Come back tomorrow!"));
            return;
        }

        String userServer = user.getServer();
        if (userServer == null || userServer.isBlank()) {
            sendMessage(user, ChatUtils.error("Cannot determine your current server. Please try again."));
            return;
        }

        // Request player coordinates from Network plugin via socket
        chatHandler.handle(new WaypointLocationRequest(user.getUuid()));
    }

    public void handleLocationResponse(WaypointLocationResponse response) {
        User user = userManager.getUserByUuid(response.getPlayerUuid());
        if (user == null) {
            return;
        }

        // Check if this location response was for an admin add command
        UUID uuid = UUID.fromString(user.getUuid());
        PendingAddPoint pending = pendingAddPoints.remove(uuid);
        if (pending != null && (System.currentTimeMillis() - pending.timestamp()) < 30000) {
            processAdminAddPoint(user, pending.name(), response);
            return;
        }

        Date today = getTodayDate();
        WaypointAttemptDTO attempt = getOrLoadAttempt(uuid, today);

        if (attempt == null || !"ACTIVE".equalsIgnoreCase(attempt.status()) && !"PAUSED".equalsIgnoreCase(attempt.status())) {
            return;
        }

        if (!response.isSuccess()) {
            sendMessage(user, ChatUtils.error("Failed to verify your location: %s", response.getErrorMessage() != null ? response.getErrorMessage() : "Unknown error"));
            return;
        }

        WaypointPointDTO targetPoint = globalSQL.getWaypointPoint(attempt.targetPointId());
        if (targetPoint == null) {
            sendMessage(user, ChatUtils.error("Target point not found. Please contact an admin."));
            return;
        }

        long now = System.currentTimeMillis();
        long elapsed = attempt.lastActiveAt() != null ? (now - attempt.lastActiveAt().getTime()) : 0;
        long totalActiveMs = attempt.activeTimeMs() + Math.max(0, elapsed);
        int newGuessCount = attempt.guessCount() + 1;
        String unit = getPlayerMeasurementUnit(user.getUuid());

        Coordinate playerCoord;
        try {
            playerCoord = CoordinateConverter.toRealLife(new MinecraftCoordinate(response.getX(), response.getZ()));
        } catch (OutOfProjectionBoundsException e) {
            // Outside projection! Guess still counted per spec
            WaypointAttemptDTO updated = new WaypointAttemptDTO(
                    attempt.id(), attempt.playerUuid(), attempt.date(), attempt.startPointId(), attempt.targetPointId(),
                    newGuessCount, totalActiveMs, "ACTIVE", attempt.startedAt(), null,
                    null, attempt.previousDistance(), new Timestamp(now), null
            );
            globalSQL.updateWaypointAttempt(updated);
            activeAttempts.put(uuid, updated);

            sendMessage(user, ChatUtils.error("You are outside the real-world projection area! This location cannot be used for distance checks. (Guess #%s)", String.valueOf(newGuessCount)));
            return;
        }

        Coordinate targetCoord;
        try {
            targetCoord = CoordinateConverter.toRealLife(new MinecraftCoordinate(targetPoint.x(), targetPoint.z()));
        } catch (OutOfProjectionBoundsException e) {
            sendMessage(user, ChatUtils.error("Error calculating target distance. Please contact an admin."));
            return;
        }

        double distanceMetres = playerCoord.distanceTo(targetCoord);

        if (distanceMetres <= winRadiusMetres) {
            // Challenge Completed!
            double score = calculateScore(newGuessCount, totalActiveMs);
            WaypointAttemptDTO completed = new WaypointAttemptDTO(
                    attempt.id(), attempt.playerUuid(), attempt.date(), attempt.startPointId(), attempt.targetPointId(),
                    newGuessCount, totalActiveMs, "COMPLETED", attempt.startedAt(), new Timestamp(now),
                    distanceMetres, attempt.previousDistance(), new Timestamp(now), score
            );
            globalSQL.updateWaypointAttempt(completed);
            activeAttempts.put(uuid, completed);

            sendMessage(user, ChatUtils.title("Waypoint Challenge Complete!"));
            sendMessage(user, ChatUtils.success("Congratulations! You found the target location '%s'!", targetPoint.name()));
            sendMessage(user, ChatUtils.line("Guesses: ").append(Component.text(newGuessCount, NamedTextColor.GREEN))
                    .append(ChatUtils.line(" | Time: ")).append(Component.text(formatDuration(totalActiveMs), NamedTextColor.AQUA)));

            updateLobbyHologram();
        } else {
            // Not at target
            Double prevDist = attempt.previousDistance();
            String deltaMsg = "";
            if (prevDist != null) {
                double delta = distanceMetres - prevDist;
                if (Math.abs(delta) >= 1.0) {
                    if (delta < 0) {
                        deltaMsg = " (" + formatDistance(Math.abs(delta), unit) + " closer)";
                    } else {
                        deltaMsg = " (" + formatDistance(delta, unit) + " further)";
                    }
                }
            }

            WaypointAttemptDTO updated = new WaypointAttemptDTO(
                    attempt.id(), attempt.playerUuid(), attempt.date(), attempt.startPointId(), attempt.targetPointId(),
                    newGuessCount, totalActiveMs, "ACTIVE", attempt.startedAt(), null,
                    null, distanceMetres, new Timestamp(now), null
            );
            globalSQL.updateWaypointAttempt(updated);
            activeAttempts.put(uuid, updated);

            sendMessage(user, ChatUtils.line("Distance to target: ")
                    .append(Component.text(formatDistance(distanceMetres, unit), NamedTextColor.YELLOW, TextDecoration.BOLD))
                    .append(Component.text(deltaMsg, deltaMsg.contains("closer") ? NamedTextColor.GREEN : NamedTextColor.RED))
                    .append(ChatUtils.greyText(" [Guess #" + newGuessCount + "]")));
        }
    }

    public void giveUpChallenge(User user) {
        if (!enabled) {
            sendMessage(user, ChatUtils.error("The Waypoint minigame is currently disabled."));
            return;
        }

        UUID uuid = UUID.fromString(user.getUuid());
        Date today = getTodayDate();
        WaypointAttemptDTO attempt = getOrLoadAttempt(uuid, today);

        if (attempt == null || (!"ACTIVE".equalsIgnoreCase(attempt.status()) && !"PAUSED".equalsIgnoreCase(attempt.status()))) {
            sendMessage(user, ChatUtils.error("You don't have an active Waypoint challenge to give up."));
            return;
        }

        long now = System.currentTimeMillis();
        long elapsed = attempt.lastActiveAt() != null ? (now - attempt.lastActiveAt().getTime()) : 0;
        long totalActiveMs = attempt.activeTimeMs() + Math.max(0, elapsed);

        WaypointAttemptDTO abandoned = new WaypointAttemptDTO(
                attempt.id(), attempt.playerUuid(), attempt.date(), attempt.startPointId(), attempt.targetPointId(),
                attempt.guessCount(), totalActiveMs, "ABANDONED", attempt.startedAt(), new Timestamp(now),
                attempt.finalDistance(), attempt.previousDistance(), new Timestamp(now), null
        );
        globalSQL.updateWaypointAttempt(abandoned);
        activeAttempts.put(uuid, abandoned);

        sendMessage(user, ChatUtils.error("You have abandoned today's Waypoint challenge. Better luck tomorrow!"));
    }

    public void showInfo(User user) {
        Date today = getTodayDate();
        UUID uuid = UUID.fromString(user.getUuid());
        WaypointAttemptDTO attempt = getOrLoadAttempt(uuid, today);

        sendMessage(user, ChatUtils.title("--- Waypoint Challenge Info ---"));
        sendMessage(user, ChatUtils.line("Date: ").append(Component.text(today.toString(), NamedTextColor.YELLOW)));

        if (attempt == null) {
            sendMessage(user, ChatUtils.line("Status: ").append(Component.text("Not Started", NamedTextColor.WHITE)));
            sendMessage(user, ChatUtils.line("Type ").append(Component.text("/waypoint start", NamedTextColor.GREEN)).append(ChatUtils.line(" to play today's challenge!")));
        } else {
            NamedTextColor statusColor = switch (attempt.status().toUpperCase()) {
                case "COMPLETED" -> NamedTextColor.GREEN;
                case "ACTIVE", "PAUSED" -> NamedTextColor.YELLOW;
                case "ABANDONED" -> NamedTextColor.RED;
                default -> NamedTextColor.GRAY;
            };
            sendMessage(user, ChatUtils.line("Status: ").append(Component.text(attempt.status(), statusColor)));
            sendMessage(user, ChatUtils.line("Guesses: ").append(Component.text(attempt.guessCount(), NamedTextColor.AQUA)));

            long totalTime = attempt.activeTimeMs();
            if ("ACTIVE".equalsIgnoreCase(attempt.status()) && attempt.lastActiveAt() != null) {
                totalTime += Math.max(0, System.currentTimeMillis() - attempt.lastActiveAt().getTime());
            }
            sendMessage(user, ChatUtils.line("Active Time: ").append(Component.text(formatDuration(totalTime), NamedTextColor.AQUA)));
        }

        String unit = getPlayerMeasurementUnit(user.getUuid());
        sendMessage(user, ChatUtils.line("Units: ").append(Component.text(unit, NamedTextColor.GOLD)));
    }

    public void showLeaderboard(User user, Date date) {
        List<WaypointLeaderboardEntryDTO> entries = globalSQL.getWaypointLeaderboard(date, 10);

        sendMessage(user, ChatUtils.title("--- Waypoint Leaderboard (" + date.toString() + ") ---"));
        if (entries.isEmpty()) {
            sendMessage(user, ChatUtils.greyText("No completions recorded for this date."));
            return;
        }

        for (WaypointLeaderboardEntryDTO entry : entries) {
            sendMessage(user, Component.text("#" + entry.rank() + " ", NamedTextColor.GOLD)
                    .append(Component.text(entry.playerName(), NamedTextColor.GREEN))
                    .append(ChatUtils.line(" - " + entry.guessCount() + " guesses (" + formatDuration(entry.activeTimeMs()) + ")")));
        }
    }

    public void showHistory(User user, String targetUuid, String targetName) {
        List<WaypointAttemptDTO> history = globalSQL.getPlayerWaypointHistory(targetUuid, 10);

        sendMessage(user, ChatUtils.title("--- Waypoint History: " + targetName + " ---"));
        if (history.isEmpty()) {
            sendMessage(user, ChatUtils.greyText("No challenge history found."));
            return;
        }

        for (WaypointAttemptDTO entry : history) {
            NamedTextColor statusColor = switch (entry.status().toUpperCase()) {
                case "COMPLETED" -> NamedTextColor.GREEN;
                case "ACTIVE", "PAUSED" -> NamedTextColor.YELLOW;
                case "ABANDONED" -> NamedTextColor.RED;
                default -> NamedTextColor.GRAY;
            };

            Component line = Component.text(entry.date().toString() + ": ", NamedTextColor.YELLOW)
                    .append(Component.text(entry.status(), statusColor))
                    .append(ChatUtils.line(" - " + entry.guessCount() + " guesses"));

            if ("COMPLETED".equalsIgnoreCase(entry.status())) {
                line = line.append(ChatUtils.line(" (" + formatDuration(entry.activeTimeMs()) + ")"));
            }
            sendMessage(user, line);
        }
    }

    public void toggleReminders(User user, boolean enabled) {
        String unit = getPlayerMeasurementUnit(user.getUuid());
        globalSQL.setWaypointPlayerSettings(user.getUuid(), enabled, unit);
        if (enabled) {
            sendMessage(user, ChatUtils.success("Waypoint daily login reminders enabled."));
        } else {
            sendMessage(user, ChatUtils.success("Waypoint daily login reminders disabled."));
        }
    }

    public void setUnits(User user, String unit) {
        unit = unit.toUpperCase();
        if (!"METRIC".equals(unit) && !"IMPERIAL".equals(unit)) {
            sendMessage(user, ChatUtils.error("Invalid measurement unit. Choose METRIC or IMPERIAL."));
            return;
        }

        WaypointPlayerSettingsDTO settings = globalSQL.getWaypointPlayerSettings(user.getUuid());
        boolean reminders = settings == null || settings.remindersEnabled();
        globalSQL.setWaypointPlayerSettings(user.getUuid(), reminders, unit);
        sendMessage(user, ChatUtils.success("Measurement unit set to %s.", unit));
    }

    public String getPlayerMeasurementUnit(String uuid) {
        WaypointPlayerSettingsDTO settings = globalSQL.getWaypointPlayerSettings(uuid);
        if (settings != null && settings.measurementUnit() != null) {
            return settings.measurementUnit().toUpperCase();
        }
        return "METRIC";
    }

    // ================= Admin Operations ================= //

    public void requestAdminAddPoint(User user, String name) {
        if (name == null || name.isBlank() || name.length() > 64) {
            sendMessage(user, ChatUtils.error("Point name must be between 1 and 64 characters."));
            return;
        }

        UUID uuid = UUID.fromString(user.getUuid());
        pendingAddPoints.put(uuid, new PendingAddPoint(name, System.currentTimeMillis()));

        // Request player location from Paper server
        chatHandler.handle(new WaypointLocationRequest(user.getUuid()));
        sendMessage(user, ChatUtils.line("Querying your current location..."));
    }

    public void addPointDirect(User user, String name, String server, String world, double x, double y, double z, float yaw, float pitch) {
        if (name == null || name.isBlank() || name.length() > 64) {
            if (user != null) sendMessage(user, ChatUtils.error("Point name must be between 1 and 64 characters."));
            return;
        }

        // Validate projection bounds
        try {
            CoordinateConverter.toRealLife(new MinecraftCoordinate(x, z));
        } catch (OutOfProjectionBoundsException e) {
            if (user != null) sendMessage(user, ChatUtils.error("Cannot add point: Location (%.1f, %.1f) is outside real-world projection bounds!", String.valueOf(x), String.valueOf(z)));
            return;
        }

        int coordId = globalSQL.createCoordinate(server, world, x, y, z, yaw, pitch);
        if (coordId <= 0) {
            if (user != null) sendMessage(user, ChatUtils.error("Failed to save coordinates to database."));
            return;
        }

        int pointId = globalSQL.addWaypointPoint(name, coordId);
        if (pointId > 0) {
            if (user != null) sendMessage(user, ChatUtils.success("Successfully added Waypoint point '%s' (ID: %d).", name, String.valueOf(pointId)));
            log.info("Added waypoint point: " + name + " (ID " + pointId + ") at " + server + "/" + world + " (" + x + ", " + y + ", " + z + ")");
        } else {
            if (user != null) sendMessage(user, ChatUtils.error("Failed to add waypoint point to database."));
        }
    }

    private void processAdminAddPoint(User user, String name, WaypointLocationResponse response) {
        if (!response.isSuccess()) {
            sendMessage(user, ChatUtils.error("Failed to get your location: %s", response.getErrorMessage() != null ? response.getErrorMessage() : "Unknown error"));
            return;
        }

        String server = user.getServer();
        String world = response.getWorld();
        double x = response.getX();
        double y = response.getY();
        double z = response.getZ();

        addPointDirect(user, name, server, world, x, y, z, 0.0f, 0.0f);
    }

    public void setPointEnabled(User user, int id, boolean enable) {
        WaypointPointDTO point = globalSQL.getWaypointPoint(id);
        if (point == null) {
            sendMessage(user, ChatUtils.error("Waypoint point with ID %d not found.", String.valueOf(id)));
            return;
        }

        globalSQL.setWaypointPointEnabled(id, enable);
        sendMessage(user, ChatUtils.success("Set waypoint point '%s' (ID: %d) enabled = %s.", point.name(), String.valueOf(id), String.valueOf(enable)));
    }

    public void listPoints(User user) {
        List<WaypointPointDTO> points = globalSQL.getAllWaypointPoints(false);
        sendMessage(user, ChatUtils.title("--- Waypoint Points (" + points.size() + ") ---"));
        if (points.isEmpty()) {
            sendMessage(user, ChatUtils.greyText("No waypoint points created yet. Use /waypoint admin add <name> to add one."));
            return;
        }

        for (WaypointPointDTO p : points) {
            NamedTextColor statusColor = p.enabled() ? NamedTextColor.GREEN : NamedTextColor.RED;
            sendMessage(user, Component.text("#" + p.id() + " ", NamedTextColor.GOLD)
                    .append(Component.text(p.name() + " ", NamedTextColor.WHITE))
                    .append(Component.text("[" + (p.enabled() ? "ENABLED" : "DISABLED") + "] ", statusColor))
                    .append(ChatUtils.greyText("(" + p.server() + "/" + p.world() + ": " + (int)p.x() + ", " + (int)p.y() + ", " + (int)p.z() + ")")));
        }
    }

    public void forceGenerateDaily(User user, LocalDate date) {
        Date sqlDate = Date.valueOf(date);
        globalSQL.update("DELETE FROM waypoint_daily WHERE date = ?;", sqlDate);
        WaypointDailyDTO daily = generateDailyWaypoint(date);
        if (daily != null) {
            WaypointPointDTO start = globalSQL.getWaypointPoint(daily.startPointId());
            WaypointPointDTO target = globalSQL.getWaypointPoint(daily.targetPointId());
            sendMessage(user, ChatUtils.success("Forced daily challenge for %s: %s -> %s", date.toString(), start != null ? start.name() : "?", target != null ? target.name() : "?"));
            updateLobbyHologram();
        } else {
            sendMessage(user, ChatUtils.error("Failed to generate daily challenge for %s. Check console logs.", date.toString()));
        }
    }

    public void handleHologramRequest(WaypointHologramRequest request) {
        updateLobbyHologram();
    }

    public void updateLobbyHologram() {
        if (!enabled || !hologramEnabled) {
            chatHandler.handle(new WaypointHologramUpdateEvent(false, hologramServer, hologramWorld, hologramX, hologramY, hologramZ, Collections.emptyList()));
            return;
        }

        Date today = getTodayDate();
        List<WaypointLeaderboardEntryDTO> topEntries = globalSQL.getWaypointLeaderboard(today, 5);

        List<String> lines = new ArrayList<>();
        lines.add("&6&lDaily Waypoint Challenge");
        lines.add("&eNavigate to today's mystery location!");
        lines.add("&7--------------------");
        lines.add("&b&lToday's Top Navigators:");

        if (topEntries.isEmpty()) {
            lines.add("&7No completions yet today!");
            lines.add("&7Be the first to complete it!");
        } else {
            for (WaypointLeaderboardEntryDTO entry : topEntries) {
                lines.add("&e#" + entry.rank() + " &a" + entry.playerName() + " &7- &f" + entry.guessCount() + " guesses &7(&f" + formatDuration(entry.activeTimeMs()) + "&7)");
            }
        }

        lines.add("&7--------------------");
        lines.add("&fType &e/waypoint start &fto play!");

        chatHandler.handle(new WaypointHologramUpdateEvent(true, hologramServer, hologramWorld, hologramX, hologramY, hologramZ, lines));
    }

    public void executeWaypointCommand(User user, boolean hasUsePermission, boolean hasAdminPermission, String[] args) {
        if (!enabled) {
            sendMessage(user, ChatUtils.error("The Waypoint minigame is currently disabled."));
            return;
        }

        if (args.length == 0 || args[0].equalsIgnoreCase("info")) {
            if (!hasUsePermission) {
                sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                return;
            }
            showInfo(user);
            return;
        }

        String sub = args[0].toLowerCase();
        switch (sub) {
            case "start" -> {
                if (!hasUsePermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                    return;
                }
                startChallenge(user);
            }
            case "guess" -> {
                if (!hasUsePermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                    return;
                }
                submitGuess(user);
            }
            case "giveup" -> {
                if (!hasUsePermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                    return;
                }
                giveUpChallenge(user);
            }
            case "leaderboard" -> {
                if (!hasUsePermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                    return;
                }
                Date targetDate = getTodayDate();
                if (args.length > 1) {
                    if (args[1].equalsIgnoreCase("yesterday")) {
                        targetDate = Date.valueOf(LocalDate.now(ZoneOffset.UTC).minusDays(1));
                    } else if (!args[1].equalsIgnoreCase("today")) {
                        try {
                            targetDate = Date.valueOf(args[1]);
                        } catch (IllegalArgumentException e) {
                            sendMessage(user, ChatUtils.error("Invalid date format. Use YYYY-MM-DD or 'today'/'yesterday'."));
                            return;
                        }
                    }
                }
                showLeaderboard(user, targetDate);
            }
            case "history" -> {
                if (!hasUsePermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                    return;
                }
                if (args.length > 1) {
                    String targetName = args[1];
                    String targetUuid = globalSQL.getString("SELECT uuid FROM player_data WHERE name = '" + targetName + "';");
                    if (targetUuid == null) {
                        sendMessage(user, ChatUtils.error("Player '%s' not found.", targetName));
                        return;
                    }
                    showHistory(user, targetUuid, targetName);
                } else {
                    showHistory(user, user.getUuid(), user.getName());
                }
            }
            case "reminders" -> {
                if (!hasUsePermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                    return;
                }
                if (args.length < 2) {
                    sendMessage(user, ChatUtils.error("Usage: /waypoint reminders <on|off>"));
                    return;
                }
                boolean enable = args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("true");
                toggleReminders(user, enable);
            }
            case "units" -> {
                if (!hasUsePermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
                    return;
                }
                if (args.length < 2) {
                    sendMessage(user, ChatUtils.error("Usage: /waypoint units <metric|imperial>"));
                    return;
                }
                setUnits(user, args[1]);
            }
            case "admin" -> {
                if (!hasAdminPermission) {
                    sendMessage(user, ChatUtils.error("You do not have permission to use admin commands."));
                    return;
                }
                handleAdminCommand(user, args);
            }
            default -> sendMessage(user, ChatUtils.error("Unknown subcommand. Use /waypoint info, start, guess, giveup, leaderboard, history, reminders, units."));
        }
    }

    public void executeGuessCommand(User user, boolean hasUsePermission) {
        if (!enabled) {
            sendMessage(user, ChatUtils.error("The Waypoint minigame is currently disabled."));
            return;
        }
        if (!hasUsePermission) {
            sendMessage(user, ChatUtils.error("You do not have permission to use this command."));
            return;
        }
        submitGuess(user);
    }

    public List<String> suggestWaypointCommand(boolean hasAdminPermission, String[] args) {
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase();
            List<String> suggestions = new ArrayList<>(List.of("start", "guess", "info", "giveup", "leaderboard", "history", "reminders", "units"));
            if (hasAdminPermission) {
                suggestions.add("admin");
            }
            return suggestions.stream().filter(s -> s.startsWith(prefix)).toList();
        }

        if (args.length == 2) {
            String sub = args[0].toLowerCase();
            String prefix = args[1].toLowerCase();
            if (sub.equals("admin") && hasAdminPermission) {
                return List.of("add", "enable", "disable", "list", "force", "reload").stream().filter(s -> s.startsWith(prefix)).toList();
            }
            if (sub.equals("leaderboard")) {
                return List.of("today", "yesterday").stream().filter(s -> s.startsWith(prefix)).toList();
            }
            if (sub.equals("reminders")) {
                return List.of("on", "off").stream().filter(s -> s.startsWith(prefix)).toList();
            }
            if (sub.equals("units")) {
                return List.of("metric", "imperial").stream().filter(s -> s.startsWith(prefix)).toList();
            }
        }

        if (args.length == 3 && args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("force") && hasAdminPermission) {
            String prefix = args[2].toLowerCase();
            return List.of("today", "tomorrow").stream().filter(s -> s.startsWith(prefix)).toList();
        }

        return List.of();
    }

    private void handleAdminCommand(User user, String[] args) {
        if (args.length < 2) {
            sendMessage(user, ChatUtils.title("--- Waypoint Admin Commands ---"));
            sendMessage(user, ChatUtils.line("/waypoint admin add <name> - Add point at current location"));
            sendMessage(user, ChatUtils.line("/waypoint admin enable <id> - Enable point"));
            sendMessage(user, ChatUtils.line("/waypoint admin disable <id> - Disable point"));
            sendMessage(user, ChatUtils.line("/waypoint admin list - List all points"));
            sendMessage(user, ChatUtils.line("/waypoint admin force [today|tomorrow|<date>] - Force daily selection"));
            sendMessage(user, ChatUtils.line("/waypoint admin reload - Reload config & holograms"));
            return;
        }

        String adminSub = args[1].toLowerCase();
        switch (adminSub) {
            case "add" -> {
                if (args.length < 3) {
                    sendMessage(user, ChatUtils.error("Usage: /waypoint admin add <name>"));
                    return;
                }
                String name = args[2];
                requestAdminAddPoint(user, name);
            }
            case "enable" -> {
                if (args.length < 3) {
                    sendMessage(user, ChatUtils.error("Usage: /waypoint admin enable <id>"));
                    return;
                }
                try {
                    int id = Integer.parseInt(args[2]);
                    setPointEnabled(user, id, true);
                } catch (NumberFormatException e) {
                    sendMessage(user, ChatUtils.error("Point ID must be a number."));
                }
            }
            case "disable" -> {
                if (args.length < 3) {
                    sendMessage(user, ChatUtils.error("Usage: /waypoint admin disable <id>"));
                    return;
                }
                try {
                    int id = Integer.parseInt(args[2]);
                    setPointEnabled(user, id, false);
                } catch (NumberFormatException e) {
                    sendMessage(user, ChatUtils.error("Point ID must be a number."));
                }
            }
            case "list" -> listPoints(user);
            case "force" -> {
                LocalDate date = LocalDate.now(ZoneOffset.UTC);
                if (args.length > 2) {
                    if (args[2].equalsIgnoreCase("tomorrow")) {
                        date = date.plusDays(1);
                    } else if (!args[2].equalsIgnoreCase("today")) {
                        try {
                            date = LocalDate.parse(args[2]);
                        } catch (Exception e) {
                            sendMessage(user, ChatUtils.error("Invalid date format. Use YYYY-MM-DD."));
                            return;
                        }
                    }
                }
                forceGenerateDaily(user, date);
            }
            case "reload" -> {
                loadConfig();
                updateLobbyHologram();
                sendMessage(user, ChatUtils.success("Waypoint config reloaded and lobby hologram updated."));
            }
            default -> sendMessage(user, ChatUtils.error("Unknown admin subcommand. Type /waypoint admin for help."));
        }
    }

    private void teleportPlayerToPoint(User user, WaypointPointDTO point) {
        // Send teleport event
        WaypointTeleportEvent event = new WaypointTeleportEvent(
                user.getUuid(),
                point.world(),
                point.x(),
                point.y(),
                point.z(),
                point.yaw(),
                point.pitch()
        );

        // If player is on a different server, switch player's server first or use join_events
        if (point.server() != null && !point.server().equalsIgnoreCase(user.getServer())) {
            // Queue join event in database
            String joinEventCmd = "teleport " + point.world() + " " + point.x() + " " + point.y() + " " + point.z() + " " + point.yaw() + " " + point.pitch();
            globalSQL.update("INSERT INTO join_events(uuid, event) VALUES('" + user.getUuid() + "', '" + joinEventCmd + "') ON DUPLICATE KEY UPDATE event = VALUES(event);");
            chatHandler.handle(new SwitchServerEvent(user.getUuid(), point.server(), user.getServer(), null));
        } else {
            chatHandler.handle(event);
        }
    }

    private void sendMessage(User user, Component message) {
        chatHandler.handle(new DirectMessage(ChatChannels.GLOBAL.getChannelName(), user.getUuid(), SERVER_SENDER, message, false));
    }

    private double calculateScore(int guesses, long timeMs) {
        return (guesses * 1000000.0) + (timeMs / 1000.0);
    }

    private double calculateDistance(WaypointPointDTO p1, WaypointPointDTO p2) {
        if (p1 == null || p2 == null) {
            return -1.0;
        }
        try {
            Coordinate c1 = CoordinateConverter.toRealLife(new MinecraftCoordinate(p1.x(), p1.z()));
            Coordinate c2 = CoordinateConverter.toRealLife(new MinecraftCoordinate(p2.x(), p2.z()));
            return c1.distanceTo(c2);
        } catch (OutOfProjectionBoundsException e) {
            return -1.0;
        }
    }

    private String formatDistance(double metres, String unit) {
        if ("IMPERIAL".equalsIgnoreCase(unit)) {
            double yards = metres * 1.0936133;
            if (yards >= 1760.0) {
                double miles = metres / 1609.344;
                return String.format("%.2f miles", miles);
            } else {
                return String.format("%,d yards", Math.round(yards));
            }
        } else {
            if (metres >= 1000.0) {
                double km = metres / 1000.0;
                return String.format("%.2f km", km);
            } else {
                return String.format("%,d m", Math.round(metres));
            }
        }
    }

    private String formatDuration(long ms) {
        long seconds = ms / 1000;
        long minutes = seconds / 60;
        long remSeconds = seconds % 60;
        long hours = minutes / 60;
        long remMinutes = minutes % 60;

        if (hours > 0) {
            return String.format("%dh %dm %ds", hours, remMinutes, remSeconds);
        } else {
            return String.format("%dm %ds", minutes, remSeconds);
        }
    }
}
