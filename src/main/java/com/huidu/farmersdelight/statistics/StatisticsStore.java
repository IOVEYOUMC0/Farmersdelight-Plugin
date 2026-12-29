package com.huidu.farmersdelight.statistics;

import org.sqlite.JDBC;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/** One writer per statistics file. Only the statistics worker calls JDBC. */
class StatisticsStore implements AutoCloseable {
    record Counter(UUID player, String key, String detail) {
        String owner() {
            return player == null ? "" : player.toString();
        }
    }

    private final Path path;
    private Connection connection;

    StatisticsStore(Path path) {
        this.path = path.toAbsolutePath();
    }

    void initialize() throws IOException, SQLException {
        if (connection != null) return;
        Files.createDirectories(path.getParent());
        Properties properties = new Properties();
        properties.setProperty("busy_timeout", "1000");
        connection = new JDBC().connect("jdbc:sqlite:" + path, properties);
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS counters (
                        metric TEXT NOT NULL, detail TEXT NOT NULL, owner TEXT NOT NULL,
                        amount INTEGER NOT NULL CHECK (amount >= 0 AND typeof(amount) = 'integer'),
                        PRIMARY KEY (metric, detail, owner)
                    ) WITHOUT ROWID
                    """);
            statement.execute("""
                    CREATE INDEX IF NOT EXISTS ranked_counters
                    ON counters (metric, detail, amount DESC, owner) WHERE owner <> ''
                    """);
            statement.execute("""
                    CREATE INDEX IF NOT EXISTS player_foods ON counters(owner, detail)
                    WHERE metric = 'farmersdelight:food_consumed' AND detail <> '' AND owner <> ''
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS last_batch (
                        slot INTEGER PRIMARY KEY CHECK (slot = 1), id TEXT NOT NULL
                    )
                    """);
        }
    }

    long load(Counter counter) throws SQLException {
        try (var query = connection.prepareStatement(
                "SELECT amount FROM counters WHERE metric = ? AND detail = ? AND owner = ?")) {
            query.setString(1, counter.key());
            query.setString(2, counter.detail());
            query.setString(3, counter.owner());
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    Map<String, Long> foods(UUID player) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT detail, amount FROM counters WHERE owner = ? AND owner <> ''
                AND metric = 'farmersdelight:food_consumed' AND detail <> ''
                """)) {
            query.setString(1, player.toString());
            Map<String, Long> result = new LinkedHashMap<>();
            try (var rows = query.executeQuery()) {
                while (rows.next()) result.put(rows.getString(1), rows.getLong(2));
            }
            return result;
        }
    }

    Map<String, Long> loadTotals(UUID player, List<String> keys) throws SQLException {
        String parameters = String.join(",", Collections.nCopies(keys.size(), "?"));
        String sql = "SELECT metric, amount FROM counters WHERE owner = ? AND detail = '' AND metric IN (" + parameters + ")";
        try (var query = connection.prepareStatement(sql)) {
            query.setString(1, player == null ? "" : player.toString());
            for (int i = 0; i < keys.size(); i++) query.setString(i + 2, keys.get(i));
            Map<String, Long> result = new LinkedHashMap<>();
            try (var rows = query.executeQuery()) {
                while (rows.next()) result.put(rows.getString(1), rows.getLong(2));
            }
            return result;
        }
    }

    Map<UUID, Long> top(String key, String detail, int limit) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT owner, amount FROM counters
                WHERE metric = ? AND detail = ? AND owner <> ''
                ORDER BY amount DESC, owner LIMIT ?
                """)) {
            query.setString(1, key);
            query.setString(2, detail);
            query.setInt(3, limit);
            var result = new LinkedHashMap<UUID, Long>();
            try (var rows = query.executeQuery()) {
                while (rows.next()) result.put(UUID.fromString(rows.getString(1)), rows.getLong(2));
            }
            return Collections.unmodifiableMap(result);
        }
    }

    // The worker never sends a newer batch until this id is acknowledged. One receipt suffices
    // even if commit succeeded but the connection failed before returning to the caller.
    void write(UUID id, Map<Counter, Long> deltas) throws SQLException {
        connection.setAutoCommit(false);
        try (var receipt = connection.prepareStatement("""
                     INSERT INTO last_batch (slot, id) VALUES (1, ?)
                     ON CONFLICT (slot) DO UPDATE SET id = excluded.id WHERE id <> excluded.id
                     """);
             var update = connection.prepareStatement("""
                     INSERT INTO counters (metric, detail, owner, amount) VALUES (?, ?, ?, ?)
                     ON CONFLICT (metric, detail, owner) DO UPDATE SET
                     amount = min(amount, 9223372036854775807 - excluded.amount) + excluded.amount
                     """)) {
            receipt.setString(1, id.toString());
            if (receipt.executeUpdate() != 0) {
                for (var entry : deltas.entrySet()) {
                    Counter counter = entry.getKey();
                    update.setString(1, counter.key());
                    update.setString(2, counter.detail());
                    update.setString(3, counter.owner());
                    update.setLong(4, entry.getValue());
                    update.addBatch();
                }
                update.executeBatch();
            }
            connection.commit();
        } catch (SQLException | RuntimeException | LinkageError failure) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
        connection.setAutoCommit(true);
    }

    @Override
    public void close() throws SQLException {
        Connection previous = connection;
        connection = null;
        if (previous != null) previous.close();
    }
}
