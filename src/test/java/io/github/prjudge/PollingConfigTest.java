package io.github.prjudge;

import io.github.prjudge.ai.Ollama;
import io.github.prjudge.ai.OpenAiReview;
import io.github.prjudge.github.PullRequestPoller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static io.github.prjudge.Json.MAPPER;
import static org.junit.jupiter.api.Assertions.*;

class PollingConfigTest {
    private static final String CONFIG = """
            {"appId":51,"targets":[{"installationId":19,"repositoryId":41,"fullName":"team/device",
             "policy":{"web":true,"budgets":{}}}]}
            """;

    @Test
    void existingTargetUsesOllamaAndAnInvalidCloudSettingCannotSilentlyFallBack() throws Exception {
        var config = MAPPER.readValue(CONFIG, ObjectNode.class);
        assertInstanceOf(Ollama.class, Main.pollingModel(config.remove("openAiKeyFile")));
        config.putNull("openAiKeyFile");
        assertThrows(IllegalArgumentException.class, () -> Main.pollingModel(config.remove("openAiKeyFile")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void onlyAnExplicitPrivateKeyFileEnablesCloudPolling(@TempDir Path folder) throws Exception {
        var file = Files.writeString(folder.resolve("test.key"), "synthetic-key\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        var config = MAPPER.readValue(CONFIG, ObjectNode.class);
        config.put("openAiKeyFile", file.toString());
        assertInstanceOf(OpenAiReview.class, Main.pollingModel(config.remove("openAiKeyFile")));
        assertEquals(41, MAPPER.treeToValue(config, PullRequestPoller.class).targets().getFirst().repositoryId());
        Path link = Files.createSymbolicLink(folder.resolve("alias.key"), file);
        assertThrows(IOException.class, () -> OpenAiReview.fromKeyFile(link));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(IOException.class, () -> OpenAiReview.fromKeyFile(file));
    }
}
