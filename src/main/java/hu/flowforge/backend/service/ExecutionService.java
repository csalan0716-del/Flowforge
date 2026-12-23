
package hu.flowforge.backend.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import hu.flowforge.backend.domain.Execution;
import hu.flowforge.backend.domain.Workflow;
import hu.flowforge.backend.repository.ExecutionRepository;
import hu.flowforge.backend.repository.WorkflowRepository;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class ExecutionService {

    private final ExecutionRepository executionRepository;
    private final WorkflowRepository workflowRepository;
    private final JsonMapper jsonMapper;
    private final CodeExecutionService codeExecutionService;

    private final HttpClient httpClient;

    public ExecutionService(
            ExecutionRepository executionRepository,
            WorkflowRepository workflowRepository,
            JsonMapper jsonMapper,
            CodeExecutionService codeExecutionService
    ) {
        this.executionRepository = executionRepository;
        this.workflowRepository = workflowRepository;
        this.jsonMapper = jsonMapper;
        this.codeExecutionService = codeExecutionService;

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public Execution executeWorkflow(Long workflowId) {

        Workflow workflow = workflowRepository.findById(workflowId)
                .orElseThrow(() ->
                        new RuntimeException(
                                "Workflow not found: " + workflowId
                        )
                );

        Execution execution = new Execution(workflowId);
        execution = executionRepository.save(execution);

        List<String> results = new ArrayList<>();
        Object previousOutput = null;
        Map<Long, Object> nodeOutputs = new HashMap<>();

        try {

            JsonNode nodes = jsonMapper.readTree(
                    workflow.getNodesJson()
            );

            if (!nodes.isArray() || nodes.isEmpty()) {
                throw new RuntimeException(
                        "The workflow does not contain any nodes."
                );
            }

            JsonNode connections = jsonMapper.readTree(
                    workflow.getConnectionsJson()
            );

            if (!connections.isArray()) {
                throw new RuntimeException(
                        "Invalid workflow connections."
                );
            }

            List<JsonNode> executionOrder = resolveExecutionOrder(
                    nodes,
                    connections
            );

            for (JsonNode node : executionOrder) {


                String nodeName = node.path("name").asString();


                if ("Manual Trigger".equals(nodeName)) {

                    Map<String, Object> triggerOutput = new HashMap<>();
                    triggerOutput.put("triggered", true);
                    triggerOutput.put("message", "Workflow started manually.");

                    nodeOutputs.put(
                            node.path("id").asLong(),
                            triggerOutput
                    );
                    previousOutput = triggerOutput;

                    results.add(
                            "Manual Trigger executed successfully."
                    );

                } else if ("HTTP Request".equals(nodeName)) {

                    String method = node.path("method").asString("GET");
                    String url = node.path("url").asString();

                    String headers = node.path("headers").asString("");
                    String body = node.path("body").asString("");

                    String response = executeHttpRequest(
                            method,
                            url,
                            headers,
                            body
                    );

                    results.add(
                            "HTTP Request executed successfully.\n"
                                    + response
                    );

                } else if ("Code".equals(nodeName)) {

                    String code = node.path("code").asString("");

                    if (code.isBlank()) {
                        throw new RuntimeException(
                                "Code Node cannot be empty."
                        );
                    }
                    if (previousOutput instanceof JsonNode jsonNode) {
                        previousOutput = jsonMapper.treeToValue(
                                jsonNode,
                                Object.class
                        );
                    }

                    String response = codeExecutionService.execute(
                            code,
                            previousOutput,
                            nodeOutputs
                    );
                    previousOutput = jsonMapper.readTree(response).path("result");

                    nodeOutputs.put(
                            node.path("id").asLong(),
                            previousOutput
                    );

                    results.add(
                            "Code Node executed successfully.\n"
                                    + response
                    );

                } else {

                    throw new RuntimeException(
                            "Node execution is not supported yet: "
                                    + nodeName
                    );
                }
            }

            execution.setStatus("SUCCESS");
            execution.setOutput(String.join("\n\n", results));

        } catch (Exception exception) {

            execution.setStatus("FAILED");

            execution.setErrorMessage(
                    exception.getMessage() != null
                            ? exception.getMessage()
                            : "Unknown execution error."
            );

            execution.setOutput(
                    String.join("\n\n", results)
            );
        }

        execution.setFinishedAt(LocalDateTime.now());

        return executionRepository.save(execution);
    }

    private List<JsonNode> resolveExecutionOrder(
            JsonNode nodes,
            JsonNode connections
    ) {

        Map<Long, JsonNode> nodeMap = new HashMap<>();
        Map<Long, Long> nextNodeMap = new HashMap<>();
        Set<Long> incomingNodes = new HashSet<>();

        for (JsonNode node : nodes) {

            long id = node.path("id").asLong(-1);

            if (id < 0 || nodeMap.containsKey(id)) {
                throw new RuntimeException(
                        "Invalid or duplicate node ID."
                );
            }

            nodeMap.put(id, node);
        }

        for (JsonNode connection : connections) {

            long from = connection.path("from").asLong(-1);
            long to = connection.path("to").asLong(-1);

            if (!nodeMap.containsKey(from)
                    || !nodeMap.containsKey(to)) {
                throw new RuntimeException(
                        "Connection references a missing node."
                );
            }

            if (from == to) {
                throw new RuntimeException(
                        "A node cannot connect to itself."
                );
            }

            if (nextNodeMap.containsKey(from)) {
                throw new RuntimeException(
                        "Multiple outgoing connections are not supported yet."
                );
            }

            if (!incomingNodes.add(to)) {
                throw new RuntimeException(
                        "Multiple incoming connections are not supported yet."
                );
            }

            nextNodeMap.put(from, to);
        }

        Long currentId = null;

        for (Map.Entry<Long, JsonNode> entry : nodeMap.entrySet()) {

            String name = entry.getValue()
                    .path("name")
                    .asString();

            if ("Manual Trigger".equals(name)) {

                if (currentId != null) {
                    throw new RuntimeException(
                            "Only one Manual Trigger is supported."
                    );
                }

                currentId = entry.getKey();
            }
        }

        if (currentId == null) {
            throw new RuntimeException(
                    "The workflow must contain a Manual Trigger node."
            );
        }

        if (incomingNodes.contains(currentId)) {
            throw new RuntimeException(
                    "Manual Trigger cannot have an incoming connection."
            );
        }

        List<JsonNode> orderedNodes = new ArrayList<>();
        Set<Long> visited = new HashSet<>();

        while (currentId != null) {

            if (!visited.add(currentId)) {
                throw new RuntimeException(
                        "Circular connection detected."
                );
            }

            orderedNodes.add(nodeMap.get(currentId));

            currentId = nextNodeMap.get(currentId);
        }

        if (visited.size() != nodeMap.size()) {
            throw new RuntimeException(
                    "Some nodes are not connected to the workflow."
            );
        }

        return orderedNodes;
    }

    private String executeHttpRequest(
            String method,
            String url,
            String headers,
            String body
    ) throws Exception {

        String normalizedMethod = method.toUpperCase(Locale.ROOT);

        if (!List.of("GET", "POST", "PUT", "PATCH", "DELETE")
                .contains(normalizedMethod)) {
            throw new RuntimeException(
                    "Unsupported HTTP method: " + method
            );
        }

        URI uri = validateUrl(url);

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofSeconds(20));

        requestBuilder.header(
                "User-Agent",
                "FlowForge/1.0"
        );

        applyHeaders(requestBuilder, headers);

        switch (normalizedMethod) {

            case "GET" -> requestBuilder.GET();

            case "POST" -> requestBuilder.POST(
                    HttpRequest.BodyPublishers.ofString(body)
            );

            case "PUT" -> requestBuilder.PUT(
                    HttpRequest.BodyPublishers.ofString(body)
            );

            case "PATCH" -> requestBuilder.method(
                    "PATCH",
                    HttpRequest.BodyPublishers.ofString(body)
            );

            case "DELETE" -> requestBuilder.DELETE();

            default -> throw new RuntimeException(
                    "Unsupported HTTP method."
            );
        }

        HttpRequest request = requestBuilder.build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString()
        );

        return "HTTP Status: " + response.statusCode()
                + "\nResponse body:\n"
                + response.body();
    }

    private void applyHeaders(
            HttpRequest.Builder requestBuilder,
            String headers
    ) throws IOException {

        if (headers == null || headers.isBlank()) {
            return;
        }

        JsonNode headerNode = jsonMapper.readTree(headers);

        if (!headerNode.isObject()) {
            throw new RuntimeException(
                    "Headers must be a JSON object."
            );
        }

        for (Map.Entry<String, JsonNode> entry
                : headerNode.properties()) {

            String name = entry.getKey();
            String value = entry.getValue().asString();

            if (name.equalsIgnoreCase("host")
                    || name.equalsIgnoreCase("content-length")
                    || name.equalsIgnoreCase("connection")) {
                throw new RuntimeException(
                        "This HTTP header is not allowed: " + name
                );
            }

            requestBuilder.header(name, value);
        }
    }

    private URI validateUrl(String url)
            throws UnknownHostException {

        if (url == null || url.isBlank()) {
            throw new RuntimeException(
                    "HTTP Request URL cannot be empty."
            );
        }

        URI uri;

        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException exception) {
            throw new RuntimeException(
                    "Invalid URL."
            );
        }

        String scheme = uri.getScheme();

        if (scheme == null
                || (!scheme.equalsIgnoreCase("http")
                && !scheme.equalsIgnoreCase("https"))) {
            throw new RuntimeException(
                    "Only HTTP and HTTPS URLs are allowed."
            );
        }

        if (uri.getHost() == null
                || uri.getUserInfo() != null) {
            throw new RuntimeException(
                    "Invalid URL host."
            );
        }

        if (uri.getPort() != -1
                && uri.getPort() != 80
                && uri.getPort() != 443) {
            throw new RuntimeException(
                    "Only ports 80 and 443 are allowed."
            );
        }

        String host = uri.getHost();

        if (host.equalsIgnoreCase("localhost")
                || host.endsWith(".localhost")
                || host.endsWith(".local")) {
            throw new RuntimeException(
                    "Local addresses are not allowed."
            );
        }

        InetAddress[] addresses = InetAddress.getAllByName(host);

        if (addresses.length == 0) {
            throw new RuntimeException(
                    "URL host could not be resolved."
            );
        }

        for (InetAddress address : addresses) {

            if (address.isAnyLocalAddress()
                    || address.isLoopbackAddress()
                    || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress()
                    || address.isMulticastAddress()
                    || isUniqueLocalIpv6(address)) {

                throw new RuntimeException(
                        "Private or local network addresses are not allowed."
                );
            }
        }

        return uri;
    }

    private boolean isUniqueLocalIpv6(InetAddress address) {

        byte[] bytes = address.getAddress();

        return bytes.length == 16
                && (bytes[0] & 0xFE) == 0xFC;
    }
}
