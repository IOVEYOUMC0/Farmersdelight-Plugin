package com.huidu.farmersdelight.recipe;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.sqlite.JDBC;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

class RecipeDiscoveryStore {
    private static final String IMPORT_MARKER = "legacy-yaml-imported";
    private static final String INSERT = "INSERT OR IGNORE INTO unlocks (player, recipe) VALUES (?, ?)";
    private static final String DELETE = "DELETE FROM unlocks WHERE player = ? AND recipe = ?";

    private final Path database;
    private final Path legacyYaml;
    private boolean initialized;

    RecipeDiscoveryStore(Path database, Path legacyYaml) {
        this.database = database.toAbsolutePath();
        this.legacyYaml = legacyYaml;
    }

    void initialize() throws IOException, SQLException {
        if (initialized) return;
        Files.createDirectories(database.getParent());
        try (Connection connection = connect()) {
            try (var statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS unlocks (
                            player TEXT NOT NULL, recipe TEXT NOT NULL, PRIMARY KEY (player, recipe)
                        ) WITHOUT ROWID
                        """);
                statement.execute("CREATE TABLE IF NOT EXISTS discovery_metadata (name TEXT PRIMARY KEY)");
            }
            try (var query = connection.prepareStatement("SELECT 1 FROM discovery_metadata WHERE name = ?")) {
                query.setString(1, IMPORT_MARKER);
                try (var result = query.executeQuery()) {
                    if (result.next()) {
                        initialized = true;
                        return;
                    }
                }
            }
            importLegacy(connection);
            initialized = true;
        }
    }

    private void importLegacy(Connection connection) throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        if (Files.exists(legacyYaml)) {
            try (var reader = Files.newBufferedReader(legacyYaml, StandardCharsets.UTF_8)) {
                yaml.load(reader);
            } catch (InvalidConfigurationException e) {
                throw new IOException("Invalid recipe-discovery.yml", e);
            }
        }
        connection.setAutoCommit(false);
        try (var insert = connection.prepareStatement(INSERT);
             var marker = connection.prepareStatement("INSERT INTO discovery_metadata (name) VALUES (?)")) {
            for (var entry : yaml.getValues(false).entrySet()) {
                UUID player;
                try {
                    player = UUID.fromString(entry.getKey());
                } catch (IllegalArgumentException e) {
                    throw new IOException("Invalid player UUID in recipe-discovery.yml: " + entry.getKey(), e);
                }
                if (!(entry.getValue() instanceof List<?> recipes)) {
                    throw new IOException("Invalid recipe list for " + player);
                }
                for (Object recipe : recipes) {
                    if (!(recipe instanceof String key)) {
                        throw new IOException("Invalid recipe entry for " + player);
                    }
                    addBatch(insert, player, key);
                }
                insert.executeBatch();
            }
            marker.setString(1, IMPORT_MARKER);
            marker.executeUpdate();
            connection.commit();
        } catch (IOException | SQLException e) {
            connection.rollback();
            throw e;
        }
    }

    Set<String> load(UUID player) throws IOException, SQLException {
        return loadBatch(List.of(player)).getOrDefault(player, Set.of());
    }

    /** One connection and one indexed query for a bounded login batch. */
    Map<UUID, Set<String>> loadBatch(List<UUID> players) throws IOException, SQLException {
        if (players.isEmpty()) return Map.of();
        initialize();
        String parameters = String.join(",", java.util.Collections.nCopies(players.size(), "?"));
        Map<UUID, Set<String>> result = new HashMap<>();
        try (Connection connection = connect();
             var query = connection.prepareStatement("SELECT player, recipe FROM unlocks WHERE player IN (" + parameters + ")")) {
            for (int i = 0; i < players.size(); i++) query.setString(i + 1, players.get(i).toString());
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    UUID player = UUID.fromString(rows.getString(1));
                    result.computeIfAbsent(player, ignored -> new HashSet<>()).add(rows.getString(2));
                }
            }
            return result;
        }
    }

    void write(Map<UUID, Map<String, Boolean>> changes) throws IOException, SQLException {
        initialize();
        try (Connection connection = connect();
             var insert = connection.prepareStatement(INSERT);
             var delete = connection.prepareStatement(DELETE)) {
            connection.setAutoCommit(false);
            try {
                for (var player : changes.entrySet()) {
                    for (var change : player.getValue().entrySet()) {
                        addBatch(change.getValue() ? insert : delete, player.getKey(), change.getKey());
                    }
                }
                insert.executeBatch();
                delete.executeBatch();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        }
    }

    private static void addBatch(PreparedStatement statement, UUID player, String recipe) throws SQLException {
        statement.setString(1, player.toString());
        statement.setString(2, recipe);
        statement.addBatch();
    }

    private Connection connect() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("busy_timeout", "3000");
        return new JDBC().connect("jdbc:sqlite:" + database, properties);
    }
}
