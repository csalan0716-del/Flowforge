
package hu.flowforge.backend.service;

import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
public class CodeExecutionService {

    private static final String RUNNER_DIRECTORY =
            "C:\\dev\\FlowForge\\backend\\code_runner";

    private static final String DOCKER_IMAGE = "node:22-alpine";

    public String execute(
            String code,
            Object inputData,
            Map<Long, Object> nodeOutputs
    ) throws Exception {

        ProcessBuilder processBuilder = new ProcessBuilder(
                "docker",
                "run",
                "--rm",
                "-i",
                "--network", "none",
                "--memory", "128m",
                "--cpus", "0.5",
                "--pids-limit", "64",
                "--read-only",
                "--tmpfs", "/tmp:rw,noexec,nosuid,size=16m",
                "--security-opt", "no-new-privileges",
                "-v", RUNNER_DIRECTORY + ":/app:ro",
                "-w", "/app",
                DOCKER_IMAGE,
                "node",
                "runner.js"
        );

        processBuilder.redirectErrorStream(true);

        Process process = processBuilder.start();


        try (OutputStream output = process.getOutputStream()) {
            String input = """
        {"code": %s, "input": %s, "nodes": %s}
        """.formatted(
                    new tools.jackson.databind.json.JsonMapper()
                            .writeValueAsString(code),
                    new tools.jackson.databind.json.JsonMapper()
                            .writeValueAsString(inputData),
                    new tools.jackson.databind.json.JsonMapper()
                            .writeValueAsString(nodeOutputs)
            );

            output.write(input.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }

        boolean finished = process.waitFor(5, TimeUnit.SECONDS);


        if (!finished) {
            process.destroyForcibly();
            throw new RuntimeException(
                    "Code execution timed out after 5 seconds."
            );
        }

        StringBuilder output = new StringBuilder();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                        process.getInputStream(),
                        StandardCharsets.UTF_8
                )
        )) {
            String line;

            while ((line = reader.readLine()) != null) {
                output.append(line);
            }

        }

        if (process.exitValue() != 0) {
            throw new RuntimeException(output.toString());
        }

        return output.toString();
    }
}
