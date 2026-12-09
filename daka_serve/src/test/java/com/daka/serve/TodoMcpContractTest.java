package com.daka.serve;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TodoMcpContractTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void mcpOnlyExposesTodoToolsAndSupportsTaskLifecycle() throws Exception {
        String token = register();
        seedTodoWorkspace(token);

        mockMvc.perform(post("/mcp")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{
                      "protocolVersion":"2025-06-18",
                      "capabilities":{},
                      "clientInfo":{"name":"contract-test","version":"1.0"}
                    }}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.result.protocolVersion").value("2025-06-18"))
            .andExpect(jsonPath("$.result.serverInfo.name").value("daka-todo"));

        mockMvc.perform(post("/mcp")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
            .andExpect(status().isAccepted());

        MvcResult toolsResult = mockMvc.perform(post("/mcp")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode tools = objectMapper.readTree(toolsResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .path("result")
            .path("tools");
        assertThat(tools).hasSize(6);
        assertThat(tools).allSatisfy(tool ->
            assertThat(tool.path("name").asText()).isIn(
                "list_todo_lists",
                "list_todos",
                "create_todo",
                "update_todo",
                "complete_todo",
                "delete_todo"
            )
        );

        MvcResult createResult = callTool(token, 3, "create_todo", Map.of(
            "widget_id", 10,
            "list_id", 100,
            "title", "准备发布",
            "priority", "high",
            "important", true,
            "due_at", "2026-12-10T09:00:00+08:00",
            "recurrence", "daily",
            "tags", List.of("工作", "发布"),
            "subtasks", List.of(
                Map.of("text", "跑测试", "done", false),
                Map.of("text", "检查日志", "done", false)
            )
        ));
        JsonNode created = objectMapper.readTree(createResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .path("result")
            .path("structuredContent")
            .path("task");
        long taskId = created.path("id").asLong();
        assertThat(taskId).isEqualTo(2);
        assertThat(created.path("listName").asText()).isEqualTo("本周");
        assertThat(created.path("subtasks")).hasSize(2);

        MvcResult filteredResult = callTool(token, 4, "list_todos", Map.of(
            "widget_id", 10,
            "priority", "high",
            "tag", "发布",
            "include_completed", false
        ));
        JsonNode filtered = objectMapper.readTree(filteredResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .path("result")
            .path("structuredContent")
            .path("tasks");
        assertThat(filtered).hasSize(1);
        assertThat(filtered.get(0).path("title").asText()).isEqualTo("准备发布");
        assertThat(filtered.get(0).path("listName").asText()).isEqualTo("本周");

        callTool(token, 5, "update_todo", Map.of(
            "widget_id", 10,
            "task_id", taskId,
            "title", "准备正式发布",
            "priority", "medium",
            "tags", List.of("工作", "上线")
        ));
        callTool(token, 6, "complete_todo", Map.of(
            "widget_id", 10,
            "task_id", taskId
        ));

        JsonNode storedItems = readTodoItems(token);
        assertThat(storedItems).hasSize(3);
        JsonNode completed = findById(storedItems, taskId);
        assertThat(completed.path("status").asText()).isEqualTo("done");
        assertThat(completed.has("recurrence")).isFalse();
        JsonNode repeated = findById(storedItems, 3);
        assertThat(repeated.path("status").asText()).isEqualTo("todo");
        assertThat(repeated.path("dueAt").asText()).isEqualTo("2026-12-11T09:00+08:00");

        callTool(token, 7, "delete_todo", Map.of(
            "widget_id", 10,
            "task_id", taskId
        ));
        assertThat(findById(readTodoItems(token), taskId)).isNull();
    }

    @Test
    void mcpRejectsRequestsWithoutAuthentication() throws Exception {
        mockMvc.perform(post("/mcp")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
            .andExpect(status().isUnauthorized());
    }

    private MvcResult callTool(String token, int id, String name, Map<String, Object> arguments) throws Exception {
        return mockMvc.perform(post("/mcp")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "jsonrpc", "2.0",
                    "id", id,
                    "method", "tools/call",
                    "params", Map.of("name", name, "arguments", arguments)
                ))))
            .andExpect(status().isOk())
            .andReturn();
    }

    private void seedTodoWorkspace(String token) throws Exception {
        saveRecord(token, "domain:projects", """
            [{"id":1,"name":"工作项目","color":"#2DD4A8","icon":"🏠"}]
            """);
        saveRecord(token, "domain:widgets", """
            [
              {"id":10,"type":"todo","projectId":1},
              {"id":11,"type":"pomodoro","projectId":1}
            ]
            """);
        saveRecord(token, "todo-10-groups", """
            [{"id":100,"title":"本周","collapsed":false}]
            """);
        saveRecord(token, "todo-10-items", """
            [{"id":1,"text":"旧任务","status":"todo","priority":"none","tags":[]}]
            """);
    }

    private JsonNode readTodoItems(String token) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/storage")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode records = objectMapper.readTree(
            result.getResponse().getContentAsString(StandardCharsets.UTF_8)
        ).path("records");
        for (JsonNode record : records) {
            if ("todo-10-items".equals(record.path("key").asText())) {
                return objectMapper.readTree(record.path("value").asText());
            }
        }
        throw new AssertionError("todo record missing");
    }

    private JsonNode findById(JsonNode items, long id) {
        for (JsonNode item : items) {
            if (item.path("id").asLong() == id) return item;
        }
        return null;
    }

    private String register() throws Exception {
        String loginId = "mcp-" + UUID.randomUUID();
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "loginId", loginId,
                    "password", "CloudPassword123!"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(
            result.getResponse().getContentAsString(StandardCharsets.UTF_8)
        ).path("token").asText();
    }

    private void saveRecord(String token, String key, String value) throws Exception {
        mockMvc.perform(put("/api/storage")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("key", key, "value", value))))
            .andExpect(status().isOk());
    }
}
