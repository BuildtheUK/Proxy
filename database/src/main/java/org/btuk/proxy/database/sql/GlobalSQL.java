package org.btuk.proxy.database.sql;

import lombok.extern.java.Log;
import org.btuk.proxy.database.dto.AutoModFlagDTO;
import org.btuk.proxy.database.dto.BuildingDTO;
import org.btuk.proxy.database.dto.GridCellDTO;
import org.btuk.proxy.database.dto.PlayerBaseStats;
import org.btuk.proxy.database.dto.PlayerDTO;
import org.btuk.proxy.database.dto.TotalBaseStats;
import org.btuk.proxy.database.dto.WaypointAttemptDTO;
import org.btuk.proxy.database.dto.WaypointDailyDTO;
import org.btuk.proxy.database.dto.WaypointLeaderboardEntryDTO;
import org.btuk.proxy.database.dto.WaypointPlayerSettingsDTO;
import org.btuk.proxy.database.dto.WaypointPointDTO;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

@Log
public class GlobalSQL extends AbstractSQL {
    public GlobalSQL(DataSource datasource) {
        super(datasource);
    }

    public boolean createUser(String uuid, String name, String playerSkin) {
        if (uuid == null || name == null) {
            log.severe("createUser called with null argument(s)");
            return false;
        }

        if (playerSkin == null) {
            log.warning("createUser called without a player skin.");
        }

        final String sql = """
                INSERT INTO player_data(uuid, name, last_online, last_submit, player_skin)
                VALUES(?, ?, ?, ?, ?)
                """;

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, uuid);
            statement.setString(2, name);
            statement.setLong(3, System.currentTimeMillis());
            statement.setLong(4, 0L);
            statement.setString(5, playerSkin);

            statement.executeUpdate();
            return true;
        } catch (SQLException e) {
            log.severe("Failed to create user " + uuid + ": " + e.getMessage());
            return false;
        }
    }

    public boolean insertMessage(String recipient, String message) {
        if (recipient == null || message == null) {
            log.warning("insertMessage called with null argument(s)");
            return false;
        }

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement("INSERT INTO messages(recipient,message) VALUES(?,?);")) {
            statement.setString(1, recipient);
            statement.setString(2, message);

            statement.executeUpdate();
            return true;
        } catch (SQLException e) {
            log.severe("Failed to insert offline message for " + recipient + ": " + e.getMessage());
            return false;
        }
    }

    public List<String> getOfflineMessages(String uuid) {
        List<String> messages = new ArrayList<>();

        if (uuid == null) {
            log.warning("getOfflineMessages called with null uuid");
            return messages;
        }

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement("SELECT message FROM messages WHERE recipient=?;")) {
            statement.setString(1, uuid);

            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    messages.add(results.getString(1));
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to fetch offline messages for " + uuid + ": " + e.getMessage());
        }
        return messages;
    }

    public boolean checkIfUserExistsByName(String name) {
        if (name == null) {
            log.warning("checkIfUserExistsByName called with null name");
            return false;
        }

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement("SELECT uuid FROM player_data WHERE name=?;")) {
            statement.setString(1, name);

            try (ResultSet results = statement.executeQuery()) {
                return results.next();
            }
        } catch (SQLException e) {
            log.severe("Failed to check if user exists by name '" + name + "': " + e.getMessage());
            return false;
        }
    }

    public void saveAutoModFlags(String uuid, List<AutoModFlagDTO> flags) {
        if (uuid == null || flags == null) {
            log.warning("saveAutoModFlags called with null argument(s)");
            return;
        }

        final String deleteSql = "DELETE FROM automod_flags WHERE uuid=?;";
        final String insertSql = "INSERT INTO automod_flags(uuid, rule_id, flag_timestamp, message, message_word, flagged_word) VALUES(?,?,?,?,?,?);";

        try (Connection conn = conn()) {
            conn.setAutoCommit(false);

            try (PreparedStatement deleteStatement = conn.prepareStatement(deleteSql);
                 PreparedStatement insertStatement = conn.prepareStatement(insertSql)) {

                deleteStatement.setString(1, uuid);
                deleteStatement.executeUpdate();

                for (AutoModFlagDTO flag : flags) {
                    insertStatement.setString(1, uuid);
                    insertStatement.setString(2, flag.ruleId());
                    insertStatement.setLong(3, flag.timestamp());
                    insertStatement.setString(4, flag.message());
                    insertStatement.setString(5, truncate(flag.messageWord(), 256));
                    insertStatement.setString(6, truncate(flag.flaggedWord(), 256));
                    insertStatement.addBatch();
                }

                insertStatement.executeBatch();
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                log.severe("Failed to save automod flags for " + uuid + ": " + e.getMessage());
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            log.severe("Failed to open database connection while saving automod flags for " + uuid + ": " + e.getMessage());
        }
    }

    private String truncate(String text, int maxLength) {
        if (text == null) {
            return null;
        }
        return text.length() <= maxLength ? text : text.substring(0, maxLength);
    }

    public List<AutoModFlagDTO> getAutoModFlags(String uuid) {
        List<AutoModFlagDTO> flags = new ArrayList<>();

        if (uuid == null) {
            log.warning("getAutoModFlags called with null uuid");
            return flags;
        }

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement("SELECT rule_id, flag_timestamp, message, message_word, flagged_word FROM automod_flags WHERE uuid=?;")) {
            statement.setString(1, uuid);

            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    flags.add(new AutoModFlagDTO(
                            results.getString(1),
                            results.getLong(2),
                            results.getString(3),
                            results.getString(4),
                            results.getString(5)
                    ));
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to load automod flags for " + uuid + ": " + e.getMessage());
        }
        return flags;
    }

    public void insertModeration(String uuid, long startTime, long endTime, String reason, String type) {
        if (uuid == null || reason == null || type == null) {
            log.warning("insertModeration called with null argument(s)");
            return;
        }

        final String sql = """
                INSERT INTO moderation(uuid, start_time, end_time, reason, type)
                VALUES(?, ?, ?, ?, ?)
                """;

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, uuid);
            statement.setLong(2, startTime);
            statement.setLong(3, endTime);
            statement.setString(4, reason);
            statement.setString(5, type);

            statement.executeUpdate();
        } catch (SQLException e) {
            log.severe("Failed to insert moderation record for " + uuid + ": " + e.getMessage());
        }
    }

    public String getPlayerUuidByName(String name) {
        if (name == null) {
            return null;
        }

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement("SELECT uuid FROM player_data WHERE name=?;")) {
            statement.setString(1, name);
            try (ResultSet results = statement.executeQuery()) {
                if (results.next()) {
                    return results.getString(1);
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get player uuid for " + name + ": " + e.getMessage());
        }
        return null;
    }

    public String getPlayerUsernameByUuid(String uuid) {
        if (uuid == null) {
            return null;
        }

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement("SELECT name FROM player_data WHERE uuid=?;")) {
            statement.setString(1, uuid);
            try (ResultSet results = statement.executeQuery()) {
                if (results.next()) {
                    return results.getString(1);
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get player uuid for " + uuid + ": " + e.getMessage());
        }
        return null;
    }

    public List<PlayerDTO> getOnlinePlayers() {
        List<PlayerDTO> players = new ArrayList<>();
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement("SELECT uuid, name FROM player_data WHERE uuid IN (SELECT uuid FROM online_users);");
             ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                players.add(new PlayerDTO(results.getString(1), results.getString(2)));
            }
        } catch (SQLException e) {
            log.severe("Failed to get online players: " + e.getMessage());
        }
        return players;
    }

    private BuildingDTO mapBuilding(ResultSet results) throws SQLException {
        Timestamp timestamp = results.getTimestamp("time_added");
        return new BuildingDTO(
                results.getInt("building_id"),
                results.getString("player_id"),
                results.getString("player_name"),
                results.getBoolean("is_public"),
                results.getBoolean("player_built"),
                timestamp != null ? timestamp.toLocalDateTime() : null,
                results.getDouble("lat"),
                results.getDouble("lon")
        );
    }

    // Dynamic flexible building count with optional spatial, player, and status filters
    public int getBuildingCount(List<String> playerUuids, Double minLat, Double maxLat, Double minLon, Double maxLon, Boolean isPublic, Boolean playerBuilt) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM buildings WHERE 1=1");
        List<Object> params = new ArrayList<>();

        if (minLat != null && maxLat != null) {
            sql.append(" AND lat BETWEEN ? AND ?");
            params.add(minLat);
            params.add(maxLat);
        }
        if (minLon != null && maxLon != null) {
            sql.append(" AND lon BETWEEN ? AND ?");
            params.add(minLon);
            params.add(maxLon);
        }
        if (isPublic != null) {
            sql.append(" AND is_public = ?");
            params.add(isPublic);
        }
        if (playerBuilt != null) {
            sql.append(" AND player_built = ?");
            params.add(playerBuilt);
        }
        if (playerUuids != null && !playerUuids.isEmpty()) {
            sql.append(" AND player_id IN (");
            for (int i = 0; i < playerUuids.size(); i++) {
                sql.append(i == 0 ? "?" : ", ?");
                params.add(playerUuids.get(i));
            }
            sql.append(")");
        }

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < params.size(); i++) {
                Object param = params.get(i);
                if (param instanceof Double d) {
                    statement.setDouble(i + 1, d);
                } else if (param instanceof Boolean b) {
                    statement.setBoolean(i + 1, b);
                } else if (param instanceof String s) {
                    statement.setString(i + 1, s);
                }
            }

            try (ResultSet results = statement.executeQuery()) {
                if (results.next()) {
                    return results.getInt(1);
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get building count: " + e.getMessage());
        }
        return 0;
    }

    // Area fetch with JOIN to retrieve builder username
    public List<BuildingDTO> getBuildingsByArea(double minLat, double maxLat, double minLon, double maxLon, String playerUuid) {
        List<BuildingDTO> buildings = new ArrayList<>();

        boolean hasPlayer = (playerUuid != null && !playerUuid.isEmpty());

        // INNER JOIN on player_data table using building.player_id = player_data.uuid
        String sql = """
            SELECT 
                b.building_id, 
                b.player_id, 
                p.name AS player_name, 
                b.is_public, 
                b.player_built, 
                b.time_added, 
                b.lat, 
                b.lon
            FROM buildings b
            INNER JOIN player_data p ON b.player_id = p.uuid
            WHERE b.lat BETWEEN ? AND ? 
              AND b.lon BETWEEN ? AND ?
            """ + (hasPlayer ? "AND (b.is_public = TRUE OR b.player_id = ?);" : "AND b.is_public = TRUE;");

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setDouble(1, minLat);
            statement.setDouble(2, maxLat);
            statement.setDouble(3, minLon);
            statement.setDouble(4, maxLon);
            if (hasPlayer) {
                statement.setString(5, playerUuid);
            }
            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    buildings.add(mapBuilding(results));
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get buildings by area: " + e.getMessage());
        }
        return buildings;
    }

    //this works could be updated in the future to group buildings in a more organic way (not just a grid)
    public List<GridCellDTO> getBuildingGridCounts(double minLat, double maxLat, double minLon, double maxLon, double stepLat, double stepLon, String playerUuid) {
        List<GridCellDTO> cells = new ArrayList<>();
        boolean hasPlayer = (playerUuid != null && !playerUuid.isEmpty());

        // Anchor cells globally to (0,0) using FLOOR(coord / step) and average building positions
        String sql = """
    SELECT 
        CAST(FLOOR(lat / ?) AS SIGNED) AS cell_y,
        CAST(FLOOR(lon / ?) AS SIGNED) AS cell_x,
        AVG(lat) AS avg_lat,
        AVG(lon) AS avg_lon,
        COUNT(*) AS cell_count
    FROM buildings
    WHERE lat BETWEEN ? AND ? 
      AND lon BETWEEN ? AND ?
      """ + (hasPlayer ? "AND (is_public = TRUE OR player_id = ?) " : "AND is_public = TRUE ") + """
    GROUP BY cell_y, cell_x;
    """;

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            int idx = 1;
            statement.setDouble(idx++, stepLat);
            statement.setDouble(idx++, stepLon);

            statement.setDouble(idx++, minLat);
            statement.setDouble(idx++, maxLat);
            statement.setDouble(idx++, minLon);
            statement.setDouble(idx++, maxLon);

            if (hasPlayer) {
                statement.setString(idx++, playerUuid);
            }

            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    int cellY = results.getInt("cell_y");
                    int cellX = results.getInt("cell_x");
                    double avgLat = results.getDouble("avg_lat");
                    double avgLon = results.getDouble("avg_lon");
                    int count = results.getInt("cell_count");

                    // Calculate bounding box bounds for this specific cell grid
                    double cellMinLat = cellY * stepLat;
                    double cellMaxLat = (cellY + 1) * stepLat;
                    double cellMinLon = cellX * stepLon;
                    double cellMaxLon = (cellX + 1) * stepLon;

                    cells.add(new GridCellDTO(
                            avgLat,
                            avgLon,
                            cellMinLat,
                            cellMaxLat,
                            cellMinLon,
                            cellMaxLon,
                            cellY,
                            cellX,
                            count
                    ));
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to calculate building grid count in SQL: " + e.getMessage());
        }
        return cells;
    }

    /**
     * Retrieves overall base statistics.
     * Counts total buildings and recent buildings added within the last 30 days.
     */
    public TotalBaseStats getTotalBaseStats() {
        final String sql = """
            SELECT 
                (SELECT COUNT(*) FROM buildings) AS total_buildings,
                (SELECT COUNT(*) FROM buildings WHERE time_added >= NOW() - INTERVAL 30 DAY) AS recent_buildings,
            (SELECT COUNT(*) FROM buildings WHERE time_added < NOW() - INTERVAL 30 DAY AND time_added >= NOW() - INTERVAL 60 DAY) AS previous_buildings;
            """;

        try (Connection conn = conn();
             PreparedStatement statement = conn.prepareStatement(sql);
             ResultSet results = statement.executeQuery()) {

            if (results.next()) {
                return new TotalBaseStats(
                        results.getInt("total_buildings"),
                        results.getInt("recent_buildings"),
                        results.getInt("previous_buildings")
                );
            }
        } catch (SQLException e) {
            log.severe("Failed to fetch total base stats: " + e.getMessage());
        }
        return new TotalBaseStats(0, 0, 0);
    }

    /**
     * Retrieves aggregated statistics for a specific player by UUID.
     */
    public PlayerBaseStats getPlayerBaseStats(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            log.warning("getPlayerBaseStats called with null or empty uuid");
            return null;
        }

        final String sql = """
            SELECT 
                (SELECT COUNT(*) FROM buildings WHERE player_id = ?) AS buildings,
                (SELECT COALESCE(SUM(tpll), 0) FROM statistics WHERE uuid = ?) AS tplls,
                (SELECT COALESCE(SUM(playtime) / 1000, 0) FROM statistics WHERE uuid = ?) AS time_played,
                (SELECT COALESCE(SUM(messages), 0) FROM statistics WHERE uuid = ?) AS messages_sent;
            """;

        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, uuid);
            statement.setString(2, uuid);
            statement.setString(3, uuid);
            statement.setString(4, uuid);

            try (ResultSet results = statement.executeQuery()) {
                if (results.next()) {
                    return new PlayerBaseStats(
                            results.getInt("buildings"),
                            results.getInt("tplls"),
                            results.getInt("time_played"),
                            results.getInt("messages_sent")
                    );
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to fetch player base stats for " + uuid + ": " + e.getMessage());
        }
        return null;
    }

    public int addWaypointPoint(String name, int coordinateId) {
        final String sql = "INSERT INTO waypoint_points(name, coordinate_id, enabled) VALUES(?, ?, 1);";
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, name);
            statement.setInt(2, coordinateId);
            statement.executeUpdate();
            try (ResultSet rs = statement.getGeneratedKeys()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to add waypoint point " + name + ": " + e.getMessage());
        }
        return -1;
    }

    public boolean updateWaypointPoint(int id, String name, int coordinateId, boolean enabled) {
        final String sql = "UPDATE waypoint_points SET name = ?, coordinate_id = ?, enabled = ? WHERE id = ?;";
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, name);
            statement.setInt(2, coordinateId);
            statement.setBoolean(3, enabled);
            statement.setInt(4, id);
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            log.severe("Failed to update waypoint point " + id + ": " + e.getMessage());
            return false;
        }
    }

    public boolean setWaypointPointEnabled(int id, boolean enabled) {
        final String sql = "UPDATE waypoint_points SET enabled = ? WHERE id = ?;";
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setBoolean(1, enabled);
            statement.setInt(2, id);
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            log.severe("Failed to set waypoint point enabled " + id + ": " + e.getMessage());
            return false;
        }
    }

    public boolean deleteWaypointPoint(int id) {
        final String sql = "DELETE FROM waypoint_points WHERE id = ?;";
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setInt(1, id);
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            log.severe("Failed to delete waypoint point " + id + ": " + e.getMessage());
            return false;
        }
    }

    public WaypointPointDTO getWaypointPoint(int id) {
        final String sql = """
            SELECT p.id, p.name, p.coordinate_id, c.server, c.world, c.x, c.y, c.z, c.yaw, c.pitch, p.enabled, p.created_at
            FROM waypoint_points p
            JOIN coordinates c ON p.coordinate_id = c.id
            WHERE p.id = ?;
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setInt(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return mapWaypointPoint(rs);
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get waypoint point " + id + ": " + e.getMessage());
        }
        return null;
    }

    public WaypointPointDTO getWaypointPointByName(String name) {
        final String sql = """
            SELECT p.id, p.name, p.coordinate_id, c.server, c.world, c.x, c.y, c.z, c.yaw, c.pitch, p.enabled, p.created_at
            FROM waypoint_points p
            JOIN coordinates c ON p.coordinate_id = c.id
            WHERE p.name = ?;
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, name);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return mapWaypointPoint(rs);
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get waypoint point by name " + name + ": " + e.getMessage());
        }
        return null;
    }

    public List<WaypointPointDTO> getAllWaypointPoints(boolean onlyEnabled) {
        List<WaypointPointDTO> points = new ArrayList<>();
        final String sql = """
            SELECT p.id, p.name, p.coordinate_id, c.server, c.world, c.x, c.y, c.z, c.yaw, c.pitch, p.enabled, p.created_at
            FROM waypoint_points p
            JOIN coordinates c ON p.coordinate_id = c.id
            """ + (onlyEnabled ? "WHERE p.enabled = 1 " : "") + "ORDER BY p.id ASC;";

        try (Connection conn = conn();
             PreparedStatement statement = conn.prepareStatement(sql);
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                points.add(mapWaypointPoint(rs));
            }
        } catch (SQLException e) {
            log.severe("Failed to get all waypoint points: " + e.getMessage());
        }
        return points;
    }

    private WaypointPointDTO mapWaypointPoint(ResultSet rs) throws SQLException {
        return new WaypointPointDTO(
                rs.getInt("id"),
                rs.getString("name"),
                rs.getInt("coordinate_id"),
                rs.getString("server"),
                rs.getString("world"),
                rs.getDouble("x"),
                rs.getDouble("y"),
                rs.getDouble("z"),
                rs.getFloat("yaw"),
                rs.getFloat("pitch"),
                rs.getBoolean("enabled"),
                rs.getTimestamp("created_at")
        );
    }

    public WaypointDailyDTO getDailyWaypoint(Date date) {
        final String sql = "SELECT date, start_point_id, target_point_id, created_at FROM waypoint_daily WHERE date = ?;";
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setDate(1, date);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return new WaypointDailyDTO(
                            rs.getDate("date"),
                            rs.getInt("start_point_id"),
                            rs.getInt("target_point_id"),
                            rs.getTimestamp("created_at")
                    );
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get daily waypoint for " + date + ": " + e.getMessage());
        }
        return null;
    }

    public boolean setDailyWaypoint(Date date, int startPointId, int targetPointId) {
        final String sql = """
            INSERT INTO waypoint_daily(date, start_point_id, target_point_id)
            VALUES(?, ?, ?)
            ON DUPLICATE KEY UPDATE start_point_id = VALUES(start_point_id), target_point_id = VALUES(target_point_id);
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setDate(1, date);
            statement.setInt(2, startPointId);
            statement.setInt(3, targetPointId);
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            log.severe("Failed to set daily waypoint for " + date + ": " + e.getMessage());
            return false;
        }
    }

    public List<WaypointDailyDTO> getRecentDailyWaypoints(int days) {
        List<WaypointDailyDTO> dailyList = new ArrayList<>();
        final String sql = "SELECT date, start_point_id, target_point_id, created_at FROM waypoint_daily WHERE date >= DATE_SUB(CURDATE(), INTERVAL ? DAY) ORDER BY date DESC;";
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setInt(1, days);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    dailyList.add(new WaypointDailyDTO(
                            rs.getDate("date"),
                            rs.getInt("start_point_id"),
                            rs.getInt("target_point_id"),
                            rs.getTimestamp("created_at")
                    ));
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get recent daily waypoints: " + e.getMessage());
        }
        return dailyList;
    }

    public WaypointAttemptDTO getWaypointAttempt(String playerUuid, Date date) {
        final String sql = """
            SELECT id, player_uuid, date, start_point_id, target_point_id, guess_count, active_time_ms,
                   status, started_at, finished_at, final_distance, previous_distance, last_active_at, score
            FROM waypoint_attempts
            WHERE player_uuid = ? AND date = ?;
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, playerUuid);
            statement.setDate(2, date);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return mapWaypointAttempt(rs);
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get waypoint attempt for " + playerUuid + " on " + date + ": " + e.getMessage());
        }
        return null;
    }

    public boolean createWaypointAttempt(String playerUuid, Date date, int startPointId, int targetPointId, Timestamp startedAt) {
        final String sql = """
            INSERT INTO waypoint_attempts(player_uuid, date, start_point_id, target_point_id, guess_count, active_time_ms, status, started_at, last_active_at)
            VALUES(?, ?, ?, ?, 0, 0, 'ACTIVE', ?, ?);
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, playerUuid);
            statement.setDate(2, date);
            statement.setInt(3, startPointId);
            statement.setInt(4, targetPointId);
            statement.setTimestamp(5, startedAt);
            statement.setTimestamp(6, startedAt);
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            log.severe("Failed to create waypoint attempt: " + e.getMessage());
            return false;
        }
    }

    public boolean updateWaypointAttempt(WaypointAttemptDTO attempt) {
        final String sql = """
            UPDATE waypoint_attempts
            SET guess_count = ?, active_time_ms = ?, status = ?, finished_at = ?,
                final_distance = ?, previous_distance = ?, last_active_at = ?, score = ?
            WHERE id = ?;
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setInt(1, attempt.guessCount());
            statement.setLong(2, attempt.activeTimeMs());
            statement.setString(3, attempt.status());
            statement.setTimestamp(4, attempt.finishedAt());
            if (attempt.finalDistance() != null) {
                statement.setDouble(5, attempt.finalDistance());
            } else {
                statement.setNull(5, java.sql.Types.DOUBLE);
            }
            if (attempt.previousDistance() != null) {
                statement.setDouble(6, attempt.previousDistance());
            } else {
                statement.setNull(6, java.sql.Types.DOUBLE);
            }
            statement.setTimestamp(7, attempt.lastActiveAt());
            if (attempt.score() != null) {
                statement.setDouble(8, attempt.score());
            } else {
                statement.setNull(8, java.sql.Types.DOUBLE);
            }
            statement.setLong(9, attempt.id());
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            log.severe("Failed to update waypoint attempt " + attempt.id() + ": " + e.getMessage());
            return false;
        }
    }

    private WaypointAttemptDTO mapWaypointAttempt(ResultSet rs) throws SQLException {
        Double finalDist = rs.getObject("final_distance") != null ? rs.getDouble("final_distance") : null;
        Double prevDist = rs.getObject("previous_distance") != null ? rs.getDouble("previous_distance") : null;
        Double score = rs.getObject("score") != null ? rs.getDouble("score") : null;

        return new WaypointAttemptDTO(
                rs.getLong("id"),
                rs.getString("player_uuid"),
                rs.getDate("date"),
                rs.getInt("start_point_id"),
                rs.getInt("target_point_id"),
                rs.getInt("guess_count"),
                rs.getLong("active_time_ms"),
                rs.getString("status"),
                rs.getTimestamp("started_at"),
                rs.getTimestamp("finished_at"),
                finalDist,
                prevDist,
                rs.getTimestamp("last_active_at"),
                score
        );
    }

    public List<WaypointLeaderboardEntryDTO> getWaypointLeaderboard(Date date, int limit) {
        List<WaypointLeaderboardEntryDTO> leaderboard = new ArrayList<>();
        final String sql = """
            SELECT a.player_uuid, p.name, a.guess_count, a.active_time_ms, a.finished_at, a.score
            FROM waypoint_attempts a
            JOIN player_data p ON a.player_uuid = p.uuid
            WHERE a.date = ? AND a.status = 'COMPLETED'
            ORDER BY a.guess_count ASC, a.active_time_ms ASC, a.finished_at ASC
            LIMIT ?;
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setDate(1, date);
            statement.setInt(2, limit);
            try (ResultSet rs = statement.executeQuery()) {
                int rank = 1;
                while (rs.next()) {
                    leaderboard.add(new WaypointLeaderboardEntryDTO(
                            rank++,
                            rs.getString("player_uuid"),
                            rs.getString("name"),
                            rs.getInt("guess_count"),
                            rs.getLong("active_time_ms"),
                            rs.getTimestamp("finished_at"),
                            rs.getDouble("score")
                    ));
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to fetch waypoint leaderboard for " + date + ": " + e.getMessage());
        }
        return leaderboard;
    }

    public List<WaypointAttemptDTO> getPlayerWaypointHistory(String playerUuid, int limit) {
        List<WaypointAttemptDTO> history = new ArrayList<>();
        final String sql = """
            SELECT id, player_uuid, date, start_point_id, target_point_id, guess_count, active_time_ms,
                   status, started_at, finished_at, final_distance, previous_distance, last_active_at, score
            FROM waypoint_attempts
            WHERE player_uuid = ?
            ORDER BY date DESC
            LIMIT ?;
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, playerUuid);
            statement.setInt(2, limit);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    history.add(mapWaypointAttempt(rs));
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to fetch player waypoint history for " + playerUuid + ": " + e.getMessage());
        }
        return history;
    }

    public WaypointPlayerSettingsDTO getWaypointPlayerSettings(String playerUuid) {
        final String sql = "SELECT player_uuid, reminders_enabled, measurement_unit FROM waypoint_player_settings WHERE player_uuid = ?;";
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, playerUuid);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return new WaypointPlayerSettingsDTO(
                            rs.getString("player_uuid"),
                            rs.getBoolean("reminders_enabled"),
                            rs.getString("measurement_unit")
                    );
                }
            }
        } catch (SQLException e) {
            log.severe("Failed to get waypoint player settings for " + playerUuid + ": " + e.getMessage());
        }
        return null;
    }

    public boolean setWaypointPlayerSettings(String playerUuid, boolean remindersEnabled, String unit) {
        final String sql = """
            INSERT INTO waypoint_player_settings(player_uuid, reminders_enabled, measurement_unit)
            VALUES(?, ?, ?)
            ON DUPLICATE KEY UPDATE reminders_enabled = VALUES(reminders_enabled), measurement_unit = VALUES(measurement_unit);
            """;
        try (Connection conn = conn(); PreparedStatement statement = conn.prepareStatement(sql)) {
            statement.setString(1, playerUuid);
            statement.setBoolean(2, remindersEnabled);
            statement.setString(3, unit != null ? unit : "METRIC");
            return statement.executeUpdate() > 0;
        } catch (SQLException e) {
            log.severe("Failed to set waypoint player settings for " + playerUuid + ": " + e.getMessage());
            return false;
        }
    }

    public int createCoordinate(String server, String world, double x, double y, double z, float yaw, float pitch) {

        try (
                Connection conn = conn();
                PreparedStatement statement = conn.prepareStatement("INSERT INTO coordinates(server,world, x, y, z, yaw, pitch) VALUES(?, ?, ?, ?, ?, ?, ?);",
                        Statement.RETURN_GENERATED_KEYS)
        ) {
            statement.setString(1, server);
            statement.setString(2, world);
            statement.setDouble(3, x);
            statement.setDouble(4, y);
            statement.setDouble(5, z);
            statement.setFloat(6, yaw);
            statement.setFloat(7, pitch);
            statement.executeUpdate();

            // If the id does not exist return 0.
            ResultSet results = statement.getGeneratedKeys();
            if (results.next()) {

                return results.getInt(1);
            } else {

                return 0;
            }
        } catch (SQLException sql) {
            log.log(Level.SEVERE, "Failed to add coordinate", sql);
            return 0;
        }
    }
}
