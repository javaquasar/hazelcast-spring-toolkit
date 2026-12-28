package io.github.javaquasar.experiment.lock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FencedWriteTest {
    private static final String UNGUARDED = """
            UPDATE job_result SET payload = ?, last_fence = ?
            WHERE job_id = 'daily'
            """;
    private static final String GUARDED = UNGUARDED + " AND last_fence < ?";

    @Test
    void rejectsResumedAndDuplicateWritersAcrossConnections() throws SQLException {
        String url = "jdbc:h2:mem:protected";
        try (Connection paused = openStore(url)) {
            try (Connection successor = DriverManager.getConnection(url)) {
                assertEquals(1, write(successor, GUARDED, 42, "new"));
            }
            assertEquals(0, write(paused, GUARDED, 41, "stale"));
            assertEquals(0, write(paused, GUARDED, 42, "duplicate"));
            assertResult(paused, 42, "new");
            assertEquals(1, write(paused, GUARDED, 43, "next"));
            assertResult(paused, 43, "next");
        }
    }

    @Test
    void retainsTheFenceAfterAllConnectionsClose(@TempDir Path directory) throws SQLException {
        String url = "jdbc:h2:file:" + directory.resolve("jobs").toAbsolutePath();
        try (Connection first = openStore(url)) {
            assertEquals(1, write(first, GUARDED, 42, "committed"));
        }
        try (Connection restarted = DriverManager.getConnection(url)) {
            assertEquals(0, write(restarted, GUARDED, 41, "stale"));
            assertEquals(0, write(restarted, GUARDED, 42, "duplicate"));
            assertResult(restarted, 42, "committed");
            assertEquals(1, write(restarted, GUARDED, 43, "next"));
        }
    }

    @Test
    void withoutComparisonTheResumedWriterOverwritesTheSuccessor() throws SQLException {
        try (Connection db = openStore("jdbc:h2:mem:unprotected")) {
            assertEquals(1, write(db, UNGUARDED, 42, "new"));
            assertEquals(1, write(db, UNGUARDED, 41, "stale"));
            assertResult(db, 41, "stale");
        }
    }

    private static Connection openStore(String url) throws SQLException {
        Connection db = DriverManager.getConnection(url);
        try (var statement = db.createStatement()) {
            statement.execute("CREATE TABLE job_result(job_id VARCHAR PRIMARY KEY, payload VARCHAR, last_fence BIGINT NOT NULL)");
            statement.execute("INSERT INTO job_result VALUES ('daily', NULL, 0)");
        }
        return db;
    }

    private static int write(Connection db, String sql, long fence, String payload) throws SQLException {
        try (var update = db.prepareStatement(sql)) {
            update.setString(1, payload);
            update.setLong(2, fence);
            if (GUARDED.equals(sql)) {
                update.setLong(3, fence);
            }
            return update.executeUpdate();
        }
    }

    private static void assertResult(Connection db, long fence, String payload) throws SQLException {
        try (var query = db.createStatement();
             var row = query.executeQuery("SELECT last_fence, payload FROM job_result WHERE job_id = 'daily'")) {
            assertTrue(row.next());
            assertEquals(fence, row.getLong(1));
            assertEquals(payload, row.getString(2));
        }
    }
}
