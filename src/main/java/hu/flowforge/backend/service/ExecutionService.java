package hu.flowforge.backend.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import hu.flowforge.backend.domain.Execution;
import hu.flowforge.backend.domain.Workflow;
import hu.flowforge.backend.repository.ExecutionRepository;
import hu.flowforge.backend.repository.WorkflowRepository;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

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

    public Execution startWorkflow(Long workflowId) {
        workflowRepository.findById(workflowId)
                .orElseThrow(() -> new RuntimeException(
                        "Workflow not found: " + workflowId
                ));

        Execution execution = new Execution(workflowId);
        execution.setNodeStatusesJson("{}");
        execution = executionRepository.save(execution);

        Long executionId = execution.getId();

        CompletableFuture.runAsync(
                () -> executeWorkflowAsync(executionId, workflowId)
        );

        return execution;
    }

    public Execution getExecution(Long executionId) {
        return executionRepository.findById(executionId)
                .orElseThrow(() -> new RuntimeException(
                        "Execution not found: " + executionId
                ));
    }

    private void executeWorkflowAsync(Long executionId, Long workflowId) {
        Execution execution = executionRepository.findById(executionId)
                .orElseThrow(() -> new RuntimeException(
                        "Execution not found: " + executionId
                ));

        try {
            executeWorkflow(execution, workflowId);
        } catch (Exception exception) {
            execution.setStatus("FAILED");
            execution.setErrorMessage(
                    exception.getMessage() != null
                            ? exception.getMessage()
                            : "Unknown execution error."
            );
            execution.setFinishedAt(LocalDateTime.now());
            executionRepository.save(execution);
        }
    }

    private void executeWorkflow(Execution execution, Long workflowId) {
        Workflow workflow = workflowRepository.findById(workflowId)
                .orElseThrow(() -> new RuntimeException(
                        "Workflow not found: " + workflowId
                ));

        List<String> results = new ArrayList<>();
        Object previousOutput = null;
        Map<Long, Object> nodeOutputs = new HashMap<>();
        Map<String, String> nodeStatuses = new LinkedHashMap<>();
        Long currentNodeId = null;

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

            ExecutionGraph graph = buildExecutionGraph(
                    nodes,
                    connections
            );

            Long currentId = graph.startNodeId;
            Set<Long> executedNodes = new HashSet<>();

            while (currentId != null) {
                currentNodeId = currentId;

                nodeStatuses.put(
                        String.valueOf(currentId),
                        "RUNNING"
                );
                persistNodeStatuses(execution, nodeStatuses);

                if (!executedNodes.add(currentId)) {
                    throw new RuntimeException(
                            "Circular connection detected during execution."
                    );
                }

                JsonNode node = graph.nodeMap.get(currentId);

                if (node == null) {
                    throw new RuntimeException(
                            "Execution references a missing node."
                    );
                }

                String nodeName = node.path("name").asString();
                boolean isIfNode = isIfNode(nodeName);

                if ("Manual Trigger".equals(nodeName)) {
                    Map<String, Object> triggerOutput = new HashMap<>();
                    triggerOutput.put("triggered", true);
                    triggerOutput.put(
                            "message",
                            "Workflow started manually."
                    );

                    nodeOutputs.put(currentId, triggerOutput);
                    previousOutput = triggerOutput;

                    results.add(
                            "Manual Trigger executed successfully."
                    );

                } else if ("HTTP Request".equals(nodeName)) {
                    String method = node.path("method").asString("GET");
                    String url = node.path("url").asString();
                    String headers = node.path("headers").asString("");
                    String body = node.path("body").asString("");

                    HttpResponse<String> response = executeHttpRequest(
                            method,
                            url,
                            headers,
                            body
                    );

                    String responseBody = response.body();

                    if (responseBody == null || responseBody.isBlank()) {
                        previousOutput = "";
                    } else {
                        try {
                            JsonNode responseJson = jsonMapper.readTree(
                                    responseBody
                            );

                            previousOutput = jsonMapper.treeToValue(
                                    responseJson,
                                    Object.class
                            );

                        } catch (Exception exception) {
                            // If the response is not JSON, pass it as plain text.
                            previousOutput = responseBody;
                        }
                    }

                    nodeOutputs.put(currentId, previousOutput);

                    results.add(
                            "HTTP Request executed successfully.\n"
                                    + "HTTP Status: " + response.statusCode()
                                    + "\nResponse body:\n"
                                    + responseBody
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

                    JsonNode resultNode = jsonMapper.readTree(response)
                            .path("result");

                    previousOutput = jsonMapper.treeToValue(
                            resultNode,
                            Object.class
                    );

                    nodeOutputs.put(currentId, previousOutput);

                    results.add(
                            "Code Node executed successfully.\n"
                                    + response
                    );

                } else if (isIfNode) {
                    boolean conditionResult = evaluateCondition(
                            node,
                            previousOutput
                    );

                    String selectedBranch = conditionResult
                            ? "TRUE"
                            : "FALSE";

                    Map<String, Object> ifOutput = new HashMap<>();
                    ifOutput.put("condition", conditionResult);
                    ifOutput.put("branch", selectedBranch);

                    nodeOutputs.put(currentId, ifOutput);

                    results.add(
                            "IF Node executed successfully.\n"
                                    + "Condition result: " + conditionResult
                                    + "\nSelected branch: " + selectedBranch
                    );

                } else {
                    throw new RuntimeException(
                            "Node execution is not supported yet: "
                                    + nodeName
                    );
                }

                nodeStatuses.put(
                        String.valueOf(currentId),
                        "SUCCESS"
                );
                persistNodeStatuses(execution, nodeStatuses);

                /*
                 * IF nodes select exactly one outgoing branch.
                 * Other nodes continue through their DEFAULT connection.
                 */
                if (isIfNode) {
                    boolean conditionResult = Boolean.TRUE.equals(
                            ((Map<?, ?>) nodeOutputs.get(currentId))
                                    .get("condition")
                    );

                    String selectedBranch = conditionResult
                            ? "TRUE"
                            : "FALSE";

                    String skippedBranch = conditionResult
                            ? "FALSE"
                            : "TRUE";

                    Long skippedStartId = graph.outgoingNodes
                            .getOrDefault(currentId, Map.of())
                            .get(skippedBranch);

                    markSkippedBranch(
                            skippedStartId,
                            graph.outgoingNodes,
                            nodeStatuses,
                            new HashSet<>()
                    );
                    persistNodeStatuses(execution, nodeStatuses);

                    currentId = graph.outgoingNodes
                            .getOrDefault(currentId, Map.of())
                            .get(selectedBranch);

                } else {
                    currentId = graph.outgoingNodes
                            .getOrDefault(currentId, Map.of())
                            .get("DEFAULT");
                }
            }

            execution.setStatus("SUCCESS");
            execution.setOutput(String.join("\n\n", results));

        } catch (Exception exception) {
            if (currentNodeId != null) {
                nodeStatuses.put(
                        String.valueOf(currentNodeId),
                        "FAILED"
                );
            }

            execution.setStatus("FAILED");
            execution.setErrorMessage(
                    exception.getMessage() != null
                            ? exception.getMessage()
                            : "Unknown execution error."
            );
            execution.setOutput(
                    String.join("\n\n", results)
            );

        } finally {
            persistNodeStatuses(execution, nodeStatuses);
            execution.setFinishedAt(LocalDateTime.now());
            executionRepository.save(execution);
        }
    }

    private void persistNodeStatuses(
            Execution execution,
            Map<String, String> nodeStatuses
    ) {
        try {
            execution.setNodeStatusesJson(
                    jsonMapper.writeValueAsString(nodeStatuses)
            );
            executionRepository.save(execution);
        } catch (Exception exception) {
            throw new RuntimeException(
                    "Could not save node execution statuses.",
                    exception
            );
        }
    }
    /*
     * Builds and validates the workflow graph.
     *
     * Normal nodes:
     *   one DEFAULT outgoing connection
     *
     * IF nodes:
     *   one TRUE and one FALSE outgoing connection
     *
     * Multiple incoming connections are not supported.
     */
    private ExecutionGraph buildExecutionGraph(
            JsonNode nodes,
            JsonNode connections
    ) {
        Map<Long, JsonNode> nodeMap = new HashMap<>();
        Map<Long, Map<String, Long>> outgoingNodes = new HashMap<>();
        Map<Long, Integer> incomingCounts = new HashMap<>();

        for (JsonNode node : nodes) {
            long id = node.path("id").asLong(-1);

            if (id < 0 || nodeMap.containsKey(id)) {
                throw new RuntimeException(
                        "Invalid or duplicate node ID."
                );
            }

            nodeMap.put(id, node);
            outgoingNodes.put(id, new HashMap<>());
            incomingCounts.put(id, 0);
        }

        Long startNodeId = null;

        for (Map.Entry<Long, JsonNode> entry : nodeMap.entrySet()) {
            String name = entry.getValue()
                    .path("name")
                    .asString();

            if ("Manual Trigger".equals(name)) {
                if (startNodeId != null) {
                    throw new RuntimeException(
                            "Only one Manual Trigger is supported."
                    );
                }

                startNodeId = entry.getKey();
            }
        }

        if (startNodeId == null) {
            throw new RuntimeException(
                    "The workflow must contain a Manual Trigger node."
            );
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

            String sourceName = nodeMap.get(from)
                    .path("name")
                    .asString();

            boolean sourceIsIf = isIfNode(sourceName);
            String branch = connection.path("branch").asString("");

            String connectionKey;

            if (sourceIsIf) {
                if (!"TRUE".equals(branch)
                        && !"FALSE".equals(branch)) {
                    throw new RuntimeException(
                            "IF Node connections must have a TRUE or FALSE branch."
                    );
                }

                connectionKey = branch;

            } else {
                if (!branch.isBlank()) {
                    throw new RuntimeException(
                            "Only IF Nodes can have branch connections."
                    );
                }

                connectionKey = "DEFAULT";
            }

            Map<String, Long> nodeOutgoing = outgoingNodes.get(from);

            if (nodeOutgoing.containsKey(connectionKey)) {
                throw new RuntimeException(
                        "Duplicate outgoing connection: " + connectionKey
                );
            }

            nodeOutgoing.put(connectionKey, to);

            int incomingCount = incomingCounts.get(to) + 1;
            incomingCounts.put(to, incomingCount);

            if (incomingCount > 1) {
                throw new RuntimeException(
                        "Multiple incoming connections are not supported yet."
                );
            }
        }

        if (incomingCounts.get(startNodeId) > 0) {
            throw new RuntimeException(
                    "Manual Trigger cannot have an incoming connection."
            );
        }

        /*
         * Validate all branches, including branches that will not be
         * selected during this particular execution.
         */
        Set<Long> visited = new HashSet<>();
        Set<Long> visiting = new HashSet<>();

        validateGraph(
                startNodeId,
                outgoingNodes,
                visited,
                visiting
        );

        if (visited.size() != nodeMap.size()) {
            throw new RuntimeException(
                    "Some nodes are not connected to the workflow."
            );
        }

        return new ExecutionGraph(
                nodeMap,
                outgoingNodes,
                startNodeId
        );
    }

    /*
     * Marks every node in the branch that was not selected by the IF node.
     */
    private void markSkippedBranch(
            Long currentId,
            Map<Long, Map<String, Long>> outgoingNodes,
            Map<String, String> nodeStatuses,
            Set<Long> visited
    ) {
        if (currentId == null || !visited.add(currentId)) {
            return;
        }

        nodeStatuses.putIfAbsent(
                String.valueOf(currentId),
                "SKIPPED"
        );

        Map<String, Long> outgoing = outgoingNodes.get(currentId);

        if (outgoing == null) {
            return;
        }

        for (Long nextId : outgoing.values()) {
            markSkippedBranch(
                    nextId,
                    outgoingNodes,
                    nodeStatuses,
                    visited
            );
        }
    }

    private void validateGraph(
            Long currentId,
            Map<Long, Map<String, Long>> outgoingNodes,
            Set<Long> visited,
            Set<Long> visiting
    ) {
        if (visiting.contains(currentId)) {
            throw new RuntimeException(
                    "Circular connection detected."
            );
        }

        if (visited.contains(currentId)) {
            return;
        }

        visiting.add(currentId);

        Map<String, Long> outgoing = outgoingNodes.get(currentId);

        if (outgoing != null) {
            for (Long nextId : outgoing.values()) {
                validateGraph(
                        nextId,
                        outgoingNodes,
                        visited,
                        visiting
                );
            }
        }

        visiting.remove(currentId);
        visited.add(currentId);
    }

    private boolean isIfNode(String nodeName) {
        return nodeName != null
                && "IF".equalsIgnoreCase(nodeName.trim());
    }

    /*
     * Evaluates the IF condition against the previous node's output.
     */
    private boolean evaluateCondition(
            JsonNode node,
            Object input
    ) {
        String field = node.path("conditionField").asString("").trim();

        String operator = node.path("conditionOperator")
                .asString("equals");

        String expectedValue = node.path("conditionValue")
                .asString("");

        if (field.isBlank()) {
            throw new RuntimeException(
                    "IF Node condition field cannot be empty."
            );
        }

        Object actualValue = resolveField(input, field);

        return switch (operator) {
            case "equals" ->
                    valuesEqual(actualValue, expectedValue);

            case "notEquals" ->
                    !valuesEqual(actualValue, expectedValue);

            case "contains" ->
                    containsValue(actualValue, expectedValue);

            case "greaterThan" ->
                    compareValues(actualValue, expectedValue) > 0;

            case "lessThan" ->
                    compareValues(actualValue, expectedValue) < 0;

            case "isEmpty" ->
                    isEmptyValue(actualValue);

            case "isNotEmpty" ->
                    !isEmptyValue(actualValue);

            default -> throw new RuntimeException(
                    "Unsupported IF operator: " + operator
            );
        };
    }

    /*
     * Supports nested fields such as:
     * address.city
     * user.profile.email
     * items.0.name
     */
    private Object resolveField(
            Object source,
            String fieldPath
    ) {
        Object current = source;
        String[] parts = fieldPath.split("\\.");

        for (String part : parts) {
            if (current == null) {
                return null;
            }

            if (current instanceof Map<?, ?> map) {
                current = map.get(part);

            } else if (current instanceof List<?> list) {
                int index;

                try {
                    index = Integer.parseInt(part);
                } catch (NumberFormatException exception) {
                    return null;
                }

                if (index < 0 || index >= list.size()) {
                    return null;
                }

                current = list.get(index);

            } else if (current instanceof JsonNode jsonNode) {
                if (jsonNode.isObject()) {
                    current = jsonNode.get(part);

                } else if (jsonNode.isArray()) {
                    try {
                        int index = Integer.parseInt(part);
                        current = jsonNode.get(index);
                    } catch (NumberFormatException exception) {
                        return null;
                    }

                } else {
                    return null;
                }

            } else {
                return null;
            }
        }

        if (current instanceof JsonNode jsonNode) {
            try {
                return jsonMapper.treeToValue(
                        jsonNode,
                        Object.class
                );
            } catch (Exception exception) {
                return jsonNode.toString();
            }
        }

        return current;
    }

    private boolean valuesEqual(
            Object actualValue,
            String expectedValue
    ) {
        if (actualValue == null) {
            return expectedValue == null
                    || expectedValue.isEmpty();
        }

        if (actualValue instanceof Number) {
            try {
                BigDecimal actual = new BigDecimal(
                        actualValue.toString()
                );

                BigDecimal expected = new BigDecimal(expectedValue);

                return actual.compareTo(expected) == 0;

            } catch (NumberFormatException exception) {
                return false;
            }
        }

        return String.valueOf(actualValue).equals(expectedValue);
    }

    private boolean containsValue(
            Object actualValue,
            String expectedValue
    ) {
        if (actualValue == null) {
            return false;
        }

        if (actualValue instanceof String stringValue) {
            return stringValue.contains(expectedValue);
        }

        if (actualValue instanceof List<?> list) {
            return list.stream().anyMatch(
                    item -> valuesEqual(item, expectedValue)
            );
        }

        if (actualValue instanceof Map<?, ?> map) {
            return map.containsKey(expectedValue)
                    || map.values().stream().anyMatch(
                    item -> valuesEqual(item, expectedValue)
            );
        }

        return false;
    }

    private int compareValues(
            Object actualValue,
            String expectedValue
    ) {
        if (actualValue == null) {
            throw new RuntimeException(
                    "Cannot compare a missing or null value."
            );
        }

        try {
            BigDecimal actual = new BigDecimal(
                    actualValue.toString()
            );

            BigDecimal expected = new BigDecimal(expectedValue);

            return actual.compareTo(expected);

        } catch (NumberFormatException exception) {
            throw new RuntimeException(
                    "Greater than and less than operators require numeric values."
            );
        }
    }

    private boolean isEmptyValue(Object value) {
        if (value == null) {
            return true;
        }

        if (value instanceof String stringValue) {
            return stringValue.isBlank();
        }

        if (value instanceof List<?> list) {
            return list.isEmpty();
        }

        if (value instanceof Map<?, ?> map) {
            return map.isEmpty();
        }

        return false;
    }

    private static class ExecutionGraph {
        private final Map<Long, JsonNode> nodeMap;
        private final Map<Long, Map<String, Long>> outgoingNodes;
        private final Long startNodeId;

        private ExecutionGraph(
                Map<Long, JsonNode> nodeMap,
                Map<Long, Map<String, Long>> outgoingNodes,
                Long startNodeId
        ) {
            this.nodeMap = nodeMap;
            this.outgoingNodes = outgoingNodes;
            this.startNodeId = startNodeId;
        }
    }

    private HttpResponse<String> executeHttpRequest(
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

        return response;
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