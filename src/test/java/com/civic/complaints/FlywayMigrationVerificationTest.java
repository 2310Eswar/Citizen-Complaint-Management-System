package com.civic.complaints;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("dev")
class FlywayMigrationVerificationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("Verify Flyway migrations ran and schema history is recorded")
    void testFlywaySchemaHistory() {
        List<Map<String, Object>> history = jdbcTemplate.queryForList(
                "SELECT installed_rank, version, description, type, script, success FROM flyway_schema_history ORDER BY installed_rank"
        );
        assertFalse(history.isEmpty(), "Flyway schema history must not be empty");

        for (Map<String, Object> row : history) {
            Boolean success = (Boolean) row.get("success");
            assertTrue(success, "Migration " + row.get("version") + " (" + row.get("description") + ") must be SUCCESS");
        }
    }
}
