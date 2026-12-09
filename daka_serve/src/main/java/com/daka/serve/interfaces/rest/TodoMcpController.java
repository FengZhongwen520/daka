package com.daka.serve.interfaces.rest;

import com.daka.serve.application.TodoApplicationService;
import com.daka.serve.infrastructure.realtime.RealtimePublisher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/mcp")
public class TodoMcpController {
    private static final Set<String> PROTOCOL_VERSIONS = Set.of(
        "2024-11-05",
        "2025-03-26",
        "2025-06-18",
        "2025-11-25"
    );
    private static final String DEFAULT_PROTOCOL_VERSION = "2025-06-18";

    private final TodoApplicationService todos;
    private final RealtimePublisher realtime;
    private final ObjectMapper objectMapper;

    public TodoMcpController(
        TodoApplicationService todos,
        RealtimePublisher realtime,
        ObjectMapper objectMapper
    ) {
        this.todos = todos;
        this.realtime = realtime;
        this.objectMapper = objectMapper;
    }

    @PostMapping(consumes = "application/json", produces = "application/json")
    public ResponseEntity<Object> handle(
        @RequestAttribute("authenticatedUserId") UUID userId,
        @RequestBody JsonNode body
    ) {
        if (body.isArray()) {
            List<Object> responses = new ArrayList<>();
            for (JsonNode request : body) {
                Object response = handleOne(userId, request);
                if (response != null) responses.add(response);
            }
            if (responses.isEmpty()) return ResponseEntity.accepted().build();
            return ResponseEntity.ok(responses);
        }
        Object response = handleOne(userId, body);
        return response == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(response);
    }

    private Object handleOne(UUID userId, JsonNode request) {
        JsonNode id = request.get("id");
        String method = request.path("method").asText("");
        JsonNode params = request.path("params");
        if (id == null) {
            return null;
        }
        try {
            Object result = switch (method) {
                case "initialize" -> initialize(params);
                case "ping" -> Map.of();
                case "tools/list" -> Map.of("tools", toolDefinitions());
                case "tools/call" -> callTool(userId, params);
                default -> throw new RpcException(-32601, "Method not found: " + method);
            };
            return rpcResult(id, result);
        } catch (RpcException exception) {
            return rpcError(id, exception.code, exception.getMessage());
        } catch (Exception exception) {
            return rpcError(id, -32603, exception.getMessage() == null ? "Internal error" : exception.getMessage());
        }
    }

    private Map<String, Object> initialize(JsonNode params) {
        String requested = params.path("protocolVersion").asText(DEFAULT_PROTOCOL_VERSION);
        String protocolVersion = PROTOCOL_VERSIONS.contains(requested) ? requested : DEFAULT_PROTOCOL_VERSION;
        Map<String, Object> tools = new LinkedHashMap<>();
        tools.put("listChanged", false);
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("tools", tools);
        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", "daka-todo");
        serverInfo.put("version", "1.0.0");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", protocolVersion);
        result.put("capabilities", capabilities);
        result.put("serverInfo", serverInfo);
        result.put("instructions", "只读和编辑当前用户的待办。先调用 list_todo_lists 或 list_todos 获取 widget_id、list_id 和 task_id。修改操作需要精确的 widget_id。");
        return result;
    }

    private Object callTool(UUID userId, JsonNode params) throws Exception {
        String name = params.path("name").asText("");
        JsonNode args = params.path("arguments");
        try {
            return switch (name) {
                case "list_todo_lists" -> toolResult(Map.of(
                    "lists",
                    todos.lists(userId, longOrNull(args, "project_id"))
                ));
                case "list_todos" -> toolResult(Map.of("tasks", todos.tasks(userId, new TodoApplicationService.TodoFilter(
                    longOrNull(args, "project_id"),
                    longOrNull(args, "widget_id"),
                    textOrNull(args, "status"),
                    textOrNull(args, "priority"),
                    longOrNull(args, "list_id"),
                    textOrNull(args, "tag"),
                    textOrNull(args, "due_from"),
                    textOrNull(args, "due_to"),
                    boolOrNull(args, "include_completed")
                ))));
                case "create_todo" -> createTodo(userId, args);
                case "update_todo" -> updateTodo(userId, args);
                case "complete_todo" -> completeTodo(userId, args);
                case "delete_todo" -> deleteTodo(userId, args);
                default -> throw new RpcException(-32602, "Unknown tool: " + name);
            };
        } catch (RpcException exception) {
            throw exception;
        } catch (Exception exception) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", List.of(Map.of("type", "text", "text", "操作失败：" + safeMessage(exception))));
            result.put("isError", true);
            return result;
        }
    }

    private Object createTodo(UUID userId, JsonNode args) {
        TodoApplicationService.TaskView task = todos.create(userId, new TodoApplicationService.CreateCommand(
            longOrNull(args, "widget_id"),
            longOrNull(args, "project_id"),
            args.path("title").asText(args.path("text").asText("")),
            textOrNull(args, "status"),
            textOrNull(args, "priority"),
            boolOrNull(args, "important"),
            textOrNull(args, "due_at"),
            textOrNull(args, "recurrence"),
            stringList(args.path("tags")),
            args.path("subtasks"),
            longOrNull(args, "list_id"),
            textOrNull(args, "notes")
        ));
        publish(userId, task.widgetId(), "created", task.id());
        return toolResult(Map.of("task", task));
    }

    private Object updateTodo(UUID userId, JsonNode args) {
        long widgetId = requiredLong(args, "widget_id");
        long taskId = requiredLong(args, "task_id");
        TodoApplicationService.TaskView task = todos.update(userId, widgetId, taskId, args);
        publish(userId, widgetId, "updated", taskId);
        return toolResult(Map.of("task", task));
    }

    private Object completeTodo(UUID userId, JsonNode args) {
        long widgetId = requiredLong(args, "widget_id");
        long taskId = requiredLong(args, "task_id");
        boolean completed = !args.has("completed") || args.path("completed").asBoolean(true);
        TodoApplicationService.TaskView task = todos.complete(userId, widgetId, taskId, completed);
        publish(userId, widgetId, completed ? "completed" : "reopened", taskId);
        return toolResult(Map.of("task", task));
    }

    private Object deleteTodo(UUID userId, JsonNode args) {
        long widgetId = requiredLong(args, "widget_id");
        long taskId = requiredLong(args, "task_id");
        todos.delete(userId, widgetId, taskId);
        publish(userId, widgetId, "deleted", taskId);
        return toolResult(Map.of("deleted", true, "widgetId", widgetId, "taskId", taskId));
    }

    private Object toolResult(Object structured) {
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("content", List.of(Map.of(
                "type", "text",
                "text", objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(structured)
            )));
            result.put("structuredContent", structured);
            result.put("isError", false);
            return result;
        } catch (Exception exception) {
            throw new IllegalStateException("工具结果无法序列化", exception);
        }
    }

    private void publish(UUID userId, long widgetId, String action, long taskId) {
        realtime.send(userId, "todo.changed", Map.of(
            "widgetId", widgetId,
            "action", action,
            "taskId", taskId
        ));
    }

    private List<Map<String, Object>> toolDefinitions() {
        return List.of(
            tool(
                "list_todo_lists",
                "列出当前用户的待办清单（含组件和项目 ID）。",
                objectSchema(properties(
                    "project_id", integerProperty("项目 ID，可选")
                ), List.of()),
                true
            ),
            tool(
                "list_todos",
                "按项目、清单、状态、优先级、标签和日期筛选待办。",
                objectSchema(properties(
                    "project_id", integerProperty("项目 ID"),
                    "widget_id", integerProperty("待办组件 ID"),
                    "list_id", integerProperty("清单 ID"),
                    "status", enumProperty(List.of("all", "todo", "doing", "done")),
                    "priority", enumProperty(List.of("all", "none", "low", "medium", "high")),
                    "tag", stringProperty("标签名称，不区分大小写"),
                    "due_from", stringProperty("截止时间下限，ISO 8601 日期或时间"),
                    "due_to", stringProperty("截止时间上限，ISO 8601 日期或时间"),
                    "include_completed", booleanProperty("是否包含已完成任务，默认 false")
                ), List.of()),
                true
            ),
            tool(
                "create_todo",
                "创建待办。可用 list_id 放入清单，并设置优先级、截止时间、重复规则、标签和子任务。",
                objectSchema(properties(
                    "title", stringProperty("待办标题"),
                    "widget_id", integerProperty("待办组件 ID；只有一个待办组件时可省略"),
                    "project_id", integerProperty("项目 ID；用于自动定位唯一待办组件"),
                    "list_id", integerProperty("清单 ID"),
                    "status", enumProperty(List.of("todo", "doing", "done")),
                    "priority", enumProperty(List.of("none", "low", "medium", "high")),
                    "important", booleanProperty("是否标记为重要"),
                    "due_at", stringProperty("截止时间，ISO 8601 格式"),
                    "recurrence", enumProperty(List.of("none", "daily", "weekdays", "weekly", "monthly", "yearly")),
                    "tags", arrayProperty("string", "标签数组"),
                    "subtasks", arrayProperty("object", "子任务数组，元素可包含 text 和 done"),
                    "notes", stringProperty("备注")
                ), List.of("title")),
                false
            ),
            tool(
                "update_todo",
                "修改待办标题、状态、清单、优先级、重要标记、截止时间、重复规则、标签、子任务或备注。",
                objectSchema(properties(
                    "widget_id", integerProperty("待办组件 ID"),
                    "task_id", integerProperty("待办 ID"),
                    "title", stringProperty("新标题"),
                    "status", enumProperty(List.of("todo", "doing", "done")),
                    "list_id", integerProperty("新清单 ID；传 null 可移出清单"),
                    "priority", enumProperty(List.of("none", "low", "medium", "high")),
                    "important", booleanProperty("是否重要"),
                    "due_at", stringProperty("新截止时间，ISO 8601；传 null 可清除"),
                    "recurrence", enumProperty(List.of("none", "daily", "weekdays", "weekly", "monthly", "yearly")),
                    "tags", arrayProperty("string", "完整标签数组"),
                    "subtasks", arrayProperty("object", "完整子任务数组"),
                    "notes", stringProperty("备注")
                ), List.of("widget_id", "task_id")),
                false
            ),
            tool(
                "complete_todo",
                "完成或重新打开待办。完成的重复任务会根据重复规则生成下一次任务。",
                objectSchema(properties(
                    "widget_id", integerProperty("待办组件 ID"),
                    "task_id", integerProperty("待办 ID"),
                    "completed", booleanProperty("true 为完成，false 为重新打开；默认 true")
                ), List.of("widget_id", "task_id")),
                false
            ),
            tool(
                "delete_todo",
                "永久删除指定待办。",
                objectSchema(properties(
                    "widget_id", integerProperty("待办组件 ID"),
                    "task_id", integerProperty("待办 ID")
                ), List.of("widget_id", "task_id")),
                false
            )
        );
    }

    private Map<String, Object> tool(
        String name,
        String description,
        Map<String, Object> inputSchema,
        boolean readOnly
    ) {
        Map<String, Object> annotations = new LinkedHashMap<>();
        annotations.put("readOnlyHint", readOnly);
        annotations.put("destructiveHint", "delete_todo".equals(name));
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        tool.put("annotations", annotations);
        return tool;
    }

    private Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    private Map<String, Object> properties(Object... entries) {
        if (entries.length % 2 != 0) throw new IllegalArgumentException("属性必须成对提供");
        Map<String, Object> properties = new LinkedHashMap<>();
        for (int index = 0; index < entries.length; index += 2) {
            properties.put(String.valueOf(entries[index]), entries[index + 1]);
        }
        return properties;
    }

    private Map<String, Object> stringProperty(String description) {
        return Map.of("type", "string", "description", description);
    }

    private Map<String, Object> integerProperty(String description) {
        return Map.of("type", "integer", "description", description);
    }

    private Map<String, Object> booleanProperty(String description) {
        return Map.of("type", "boolean", "description", description);
    }

    private Map<String, Object> enumProperty(List<String> values) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("type", "string");
        property.put("enum", values);
        return property;
    }

    private Map<String, Object> arrayProperty(String itemType, String description) {
        return Map.of(
            "type", "array",
            "description", description,
            "items", Map.of("type", itemType)
        );
    }

    private Map<String, Object> rpcResult(JsonNode id, Object result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", objectMapper.convertValue(id, Object.class));
        response.put("result", result);
        return response;
    }

    private Map<String, Object> rpcError(JsonNode id, int code, String message) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0");
        response.put("id", objectMapper.convertValue(id, Object.class));
        response.put("error", Map.of("code", code, "message", message));
        return response;
    }

    private Long longOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? null : value.asLong();
    }

    private long requiredLong(JsonNode node, String field) {
        Long value = longOrNull(node, field);
        if (value == null) throw new IllegalArgumentException(field + " 不能为空");
        return value;
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private Boolean boolOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asBoolean();
    }

    private List<String> stringList(JsonNode node) {
        if (!node.isArray()) return List.of();
        List<String> values = new ArrayList<>();
        node.forEach(value -> {
            if (value.isTextual()) values.add(value.asText());
        });
        return values;
    }

    private String safeMessage(Exception exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    private static final class RpcException extends RuntimeException {
        private final int code;

        private RpcException(int code, String message) {
            super(message);
            this.code = code;
        }
    }
}
