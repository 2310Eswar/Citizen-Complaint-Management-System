package com.civic.complaints.service.workflow;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

class StateMachineConsistencyTest {

    @Test
    @DisplayName("docs/state-machine.md matches ComplaintStateMachine.TRANSITION_TABLE verbatim")
    void docsStateMachineMatchesCodeTable() throws Exception {
        Path docPath = Paths.get("..", "docs", "state-machine.md").normalize();
        if (!Files.exists(docPath)) {
            docPath = Paths.get("docs", "state-machine.md").normalize();
        }
        assertTrue(Files.exists(docPath), "Missing docs/state-machine.md at " + docPath.toAbsolutePath());

        String expected = ComplaintStateMachine.renderMarkdownDocument().replace("\r\n", "\n").trim();
        String actual = Files.readString(docPath).replace("\r\n", "\n").trim();
        assertEquals(expected, actual,
                "docs/state-machine.md has drifted from ComplaintStateMachine.TRANSITION_TABLE! Regenerate it.");
    }
}
