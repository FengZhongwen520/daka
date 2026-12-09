package com.daka.serve.application;

import com.daka.serve.domain.exception.ValidationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TodoApplicationService {
    private static final Set<String> STATUSES = Set.of("todo", "doing", "done");
    private static final Set<String> PRIORITIES = Set.of("none", "low", "medium", "high");
    private static final Set<String> RECURRENCES = Set.of("none", "daily", "weekdays", "weekly", "monthly", "yearly");
    private static final String WIDGETS_KEY = "domain:widgets";
    private static final String PROJECTS_KEY = "domain:projects";

    private final StorageApplicationService storage;
    private final ObjectMapper objectMapper;
    private final Map<UUID, Object> userLocks = new ConcurrentHashMap<>();

    public TodoApplicationService(StorageApplicationService storage, ObjectMapper objectMapper) {
        this.storage = storage;
        this.objectMapper = objectMapper;
    }

    public List<ListView> lists(UUID userId, Long projectId) {
        Workspace workspace = loadWorkspace(userId);
        return workspace.widgets().stream()
            .filter(widget -> projectId == null || widget.projectId() == projectId)
            .flatMap(widget -> workspace.groups(widget.id()).stream()
                .map(group -> new ListView(
                    widget.id(),
                    widget.projectId(),
                    workspace.projectName(widget.projectId()),
                    group.id(),
                    group.title(),
                    (int) workspace.tasks(widget.id()).stream().filter(task -> task.groupId() == group.id()).count()
                )))
            .toList();
    }

    public List<TaskView> tasks(UUID userId, TodoFilter filter) {
        Workspace workspace = loadWorkspace(userId);
        List<TaskView> result = new ArrayList<>();
        for (WidgetRef widget : workspace.widgets()) {
            if (filter.widgetId() != null && widget.id() != filter.widgetId()) continue;
            if (filter.projectId() != null && widget.projectId() != filter.projectId()) continue;
            List<GroupRecord> widgetGroups = workspace.groups(widget.id());
            for (TaskRecord task : workspace.tasks(widget.id())) {
                if (!matches(task, filter)) continue;
                result.add(toView(
                    widget,
                    workspace.projectName(widget.projectId()),
                    listName(widgetGroups, task.groupId()),
                    task
                ));
            }
        }
        result.sort(Comparator
            .comparing((TaskView task) -> task.dueAt() == null ? "" : task.dueAt())
            .thenComparing((TaskView task) -> priorityRank(task.priority()), Comparator.reverseOrder())
            .thenComparingLong(TaskView::id));
        return result;
    }

    public TaskView create(UUID userId, CreateCommand command) {
        synchronized (lock(userId)) {
            Workspace workspace = loadWorkspace(userId);
            WidgetRef widget = resolveWidget(workspace, command.widgetId(), command.projectId());
            ArrayNode tasks = workspace.rawTasks(widget.id()).deepCopy();
            long taskId = nextId(tasks);
            List<GroupRecord> groups = workspace.groups(widget.id());
            validateList(groups, command.listId());

            ObjectNode task = tasks.addObject();
            task.put("id", taskId);
            task.put("text", requireTitle(command.title()));
            task.put("status", normalizeStatus(command.status(), "todo"));
            task.put("priority", normalizePriority(command.priority()));
            task.put("important", command.important() != null ? command.important() : isImportantPriority(command.priority()));
            if (command.listId() != null) task.put("groupId", command.listId());
            putOptionalText(task, "notes", command.notes());
            putOptionalText(task, "dueAt", normalizeDueAt(command.dueAt()));
            putRecurrence(task, command.recurrence());
            putTags(task, command.tags());
            putSubtasks(task, command.subtasks(), 1);
            String now = OffsetDateTime.now().toString();
            task.put("createdAt", now);
            task.put("updatedAt", now);

            storage.save(userId, itemsKey(widget.id()), writeArray(tasks));
            TaskRecord created = readTask(tasks.get(tasks.size() - 1));
            return toView(widget, workspace.projectName(widget.projectId()), listName(groups, created.groupId()), created);
        }
    }

    public TaskView update(UUID userId, long widgetId, long taskId, JsonNode patch) {
        synchronized (lock(userId)) {
            Workspace workspace = loadWorkspace(userId);
            WidgetRef widget = resolveWidget(workspace, widgetId, null);
            ArrayNode tasks = workspace.rawTasks(widget.id()).deepCopy();
            ObjectNode task = findTask(tasks, taskId);
            List<GroupRecord> groups = workspace.groups(widget.id());

            if (patch.has("title") || patch.has("text")) {
                task.put("text", requireTitle(patch.has("title") ? patch.path("title").asText() : patch.path("text").asText()));
            }
            if (patch.has("status")) {
                task.put("status", normalizeStatus(patch.path("status").asText(), "todo"));
            }
            if (patch.has("completed")) {
                task.put("status", patch.path("completed").asBoolean() ? "done" : "todo");
            }
            if (patch.has("priority")) {
                String priority = normalizePriority(patch.path("priority").asText());
                task.put("priority", priority);
                if (!patch.has("important")) task.put("important", isImportantPriority(priority));
            }
            if (patch.has("important")) task.put("important", patch.path("important").asBoolean());
            if (patch.has("list_id")) {
                if (patch.path("list_id").isNull() || patch.path("list_id").asText().isBlank()) {
                    task.remove("groupId");
                } else {
                    long listId = patch.path("list_id").asLong();
                    validateList(groups, listId);
                    task.put("groupId", listId);
                }
            }
            if (patch.has("notes")) putOptionalText(task, "notes", patch.path("notes").asText(null));
            if (patch.has("due_at")) putOptionalText(task, "dueAt", normalizeDueAt(patch.path("due_at").asText(null)));
            if (patch.has("recurrence")) putRecurrence(task, patch.path("recurrence").asText("none"));
            if (patch.has("tags")) putTags(task, patch.path("tags"));
            if (patch.has("subtasks")) putSubtasks(task, patch.path("subtasks"), nextSubtaskId(task));
            task.put("updatedAt", OffsetDateTime.now().toString());

            TaskRecord updated = readTask(task);
            String statusBefore = updated.status();
            String previousStatus = workspace.tasks(widget.id()).stream()
                .filter(item -> item.id() == taskId)
                .map(TaskRecord::status)
                .findFirst()
                .orElse("todo");
            storage.save(userId, itemsKey(widget.id()), writeArray(tasks));

            if ("done".equals(statusBefore) && !"done".equals(previousStatus)) {
                advanceRecurring(userId, widget.id(), tasks, updated);
            }
            return toView(widget, workspace.projectName(widget.projectId()), listName(groups, updated.groupId()), updated);
        }
    }

    public void delete(UUID userId, long widgetId, long taskId) {
        synchronized (lock(userId)) {
            Workspace workspace = loadWorkspace(userId);
            WidgetRef widget = resolveWidget(workspace, widgetId, null);
            ArrayNode tasks = workspace.rawTasks(widget.id()).deepCopy();
            boolean removed = false;
            for (int index = tasks.size() - 1; index >= 0; index--) {
                if (tasks.path(index).path("id").asLong() == taskId) {
                    tasks.remove(index);
                    removed = true;
                }
            }
            if (!removed) throw new ValidationException("待办不存在");
            storage.save(userId, itemsKey(widget.id()), writeArray(tasks));
            pruneEmptyGroups(userId, widget.id(), tasks);
        }
    }

    public TaskView complete(UUID userId, long widgetId, long taskId, boolean completed) {
        ObjectNode patch = objectMapper.createObjectNode();
        patch.put("completed", completed);
        return update(userId, widgetId, taskId, patch);
    }

    private Workspace loadWorkspace(UUID userId) {
        Map<String, String> records = new LinkedHashMap<>();
        for (StorageApplicationService.StoredItem item : storage.list(userId)) {
            records.put(item.key(), item.value());
        }
        ArrayNode projectNodes = parseArray(records.get(PROJECTS_KEY));
        Map<Long, String> projectNames = new LinkedHashMap<>();
        for (JsonNode project : projectNodes) {
            projectNames.put(project.path("id").asLong(), project.path("name").asText("未命名项目"));
        }
        ArrayNode widgetNodes = parseArray(records.get(WIDGETS_KEY));
        List<WidgetRef> widgets = new ArrayList<>();
        for (JsonNode node : widgetNodes) {
            if (!"todo".equals(node.path("type").asText())) continue;
            long id = node.path("id").asLong();
            if (id <= 0) continue;
            widgets.add(new WidgetRef(id, node.path("projectId").asLong()));
        }
        return new Workspace(records, projectNames, widgets);
    }

    private WidgetRef resolveWidget(Workspace workspace, Long widgetId, Long projectId) {
        if (widgetId != null) {
            return workspace.widgets().stream()
                .filter(widget -> widget.id() == widgetId)
                .findFirst()
                .orElseThrow(() -> new ValidationException("待办组件不存在"));
        }
        List<WidgetRef> candidates = workspace.widgets().stream()
            .filter(widget -> projectId == null || widget.projectId() == projectId)
            .toList();
        if (candidates.size() == 1) return candidates.get(0);
        if (candidates.isEmpty()) throw new ValidationException("没有可用的待办组件");
        throw new ValidationException("有多个待办组件，请指定 widget_id 或 project_id");
    }

    private boolean matches(TaskRecord task, TodoFilter filter) {
        if (filter.listId() != null && task.groupId() != filter.listId()) return false;
        if (filter.priority() != null && !"all".equals(filter.priority()) && !filter.priority().equals(task.priority())) return false;
        if (filter.tag() != null && !filter.tag().isBlank()
            && task.tags().stream().noneMatch(tag -> tag.equalsIgnoreCase(filter.tag().trim()))) return false;
        if (filter.status() != null && !"all".equals(filter.status()) && !filter.status().equals(task.status())) return false;
        if ((filter.status() == null || "all".equals(filter.status()))
            && !Boolean.TRUE.equals(filter.includeCompleted())
            && "done".equals(task.status())) return false;
        OffsetDateTime due = parseDue(task.dueAt());
        OffsetDateTime from = parseFilterInstant(filter.dueFrom(), false);
        OffsetDateTime to = parseFilterInstant(filter.dueTo(), true);
        if (from != null && (due == null || due.isBefore(from))) return false;
        if (to != null && (due == null || due.isAfter(to))) return false;
        return true;
    }

    private TaskView toView(WidgetRef widget, String projectName, String listName, TaskRecord task) {
        return new TaskView(
            widget.id(),
            widget.projectId(),
            projectName,
            task.id(),
            task.groupId(),
            listName,
            task.text(),
            task.status(),
            task.priority(),
            task.important(),
            task.dueAt(),
            task.recurrence(),
            task.tags(),
            task.subtasks(),
            task.notes()
        );
    }

    private void advanceRecurring(UUID userId, long widgetId, ArrayNode tasks, TaskRecord completedTask) {
        if ("none".equals(completedTask.recurrence()) || completedTask.dueAt() == null) return;
        ObjectNode next = ((ObjectNode) completedTask.node()).deepCopy();
        next.put("id", nextId(tasks));
        next.put("status", "todo");
        next.put("dueAt", advanceDue(completedTask.dueAt(), completedTask.recurrence()));
        next.put("createdAt", OffsetDateTime.now().toString());
        next.put("updatedAt", OffsetDateTime.now().toString());
        if (next.path("subtasks").isArray()) {
            for (JsonNode subtask : next.path("subtasks")) {
                ((ObjectNode) subtask).put("done", false);
            }
        }
        tasks.add(next);
        for (JsonNode item : tasks) {
            if (item.path("id").asLong() == completedTask.id()) {
                ((ObjectNode) item).remove("recurrence");
            }
        }
        storage.save(userId, itemsKey(widgetId), writeArray(tasks));
    }

    private void pruneEmptyGroups(UUID userId, long widgetId, ArrayNode tasks) {
        Workspace workspace = loadWorkspace(userId);
        ArrayNode groups = workspace.rawGroups(widgetId).deepCopy();
        Set<Long> used = new HashSet<>();
        for (JsonNode task : tasks) {
            if (task.has("groupId")) used.add(task.path("groupId").asLong());
        }
        for (int index = groups.size() - 1; index >= 0; index--) {
            if (!used.contains(groups.path(index).path("id").asLong())) groups.remove(index);
        }
        storage.save(userId, groupsKey(widgetId), writeArray(groups));
    }

    private ArrayNode parseArray(String value) {
        if (value == null || value.isBlank()) return objectMapper.createArrayNode();
        try {
            JsonNode parsed = objectMapper.readTree(value);
            return parsed.isArray() ? (ArrayNode) parsed : objectMapper.createArrayNode();
        } catch (Exception ignored) {
            return objectMapper.createArrayNode();
        }
    }

    private String writeArray(ArrayNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new ValidationException("待办数据无法保存");
        }
    }

    private ObjectNode findTask(ArrayNode tasks, long taskId) {
        for (JsonNode item : tasks) {
            if (item.isObject() && item.path("id").asLong() == taskId) return (ObjectNode) item;
        }
        throw new ValidationException("待办不存在");
    }

    private long nextId(ArrayNode nodes) {
        long max = 0;
        for (JsonNode node : nodes) max = Math.max(max, node.path("id").asLong());
        return max + 1;
    }

    private long nextSubtaskId(ObjectNode task) {
        long max = 0;
        if (task.path("subtasks").isArray()) {
            for (JsonNode subtask : task.path("subtasks")) max = Math.max(max, subtask.path("id").asLong());
        }
        return max + 1;
    }

    private String requireTitle(String value) {
        String title = value == null ? "" : value.trim();
        if (title.isEmpty()) throw new ValidationException("待办标题不能为空");
        if (title.length() > 500) throw new ValidationException("待办标题不能超过 500 个字符");
        return title;
    }

    private String normalizeStatus(String value, String fallback) {
        String status = value == null || value.isBlank() ? fallback : value.trim().toLowerCase(Locale.ROOT);
        if (!STATUSES.contains(status)) throw new ValidationException("status 只能是 todo、doing 或 done");
        return status;
    }

    private String normalizePriority(String value) {
        String priority = value == null || value.isBlank() ? "none" : value.trim().toLowerCase(Locale.ROOT);
        if (!PRIORITIES.contains(priority)) throw new ValidationException("priority 只能是 none、low、medium 或 high");
        return priority;
    }

    private String normalizeRecurrence(String value) {
        String recurrence = value == null || value.isBlank() ? "none" : value.trim().toLowerCase(Locale.ROOT);
        if (!RECURRENCES.contains(recurrence)) {
            throw new ValidationException("recurrence 只能是 none、daily、weekdays、weekly、monthly 或 yearly");
        }
        return recurrence;
    }

    private String normalizeDueAt(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value).toString();
        } catch (DateTimeParseException ignored) {
            throw new ValidationException("due_at 必须使用 ISO 8601 时间格式");
        }
    }

    private void putOptionalText(ObjectNode node, String field, String value) {
        if (value == null || value.isBlank()) node.remove(field);
        else node.put(field, value.trim());
    }

    private void putRecurrence(ObjectNode node, String value) {
        String recurrence = normalizeRecurrence(value);
        if ("none".equals(recurrence)) node.remove("recurrence");
        else node.put("recurrence", recurrence);
    }

    private void putTags(ObjectNode node, JsonNode tagsNode) {
        Set<String> tags = new LinkedHashSet<>();
        if (tagsNode != null && tagsNode.isArray()) {
            for (JsonNode tagNode : tagsNode) {
                String tag = tagNode.asText("").trim();
                if (!tag.isEmpty() && tag.length() <= 50) tags.add(tag);
                if (tags.size() >= 20) break;
            }
        }
        if (tags.isEmpty()) node.remove("tags");
        else {
            ArrayNode tagArray = node.putArray("tags");
            tags.forEach(tagArray::add);
        }
    }

    private void putTags(ObjectNode node, List<String> values) {
        ArrayNode tags = objectMapper.createArrayNode();
        if (values != null) values.forEach(tags::add);
        putTags(node, tags);
    }

    private void putSubtasks(ObjectNode node, JsonNode subtasksNode, long firstId) {
        if (subtasksNode == null || !subtasksNode.isArray()) {
            node.remove("subtasks");
            return;
        }
        ArrayNode subtasks = node.putArray("subtasks");
        long id = firstId;
        for (JsonNode source : subtasksNode) {
            String text = source.isTextual() ? source.asText() : source.path("text").asText("");
            text = text.trim();
            if (text.isEmpty()) continue;
            if (text.length() > 300) throw new ValidationException("子任务不能超过 300 个字符");
            ObjectNode subtask = subtasks.addObject();
            subtask.put("id", source.path("id").asLong(id));
            subtask.put("text", text);
            subtask.put("done", source.path("done").asBoolean(source.path("completed").asBoolean(false)));
            id++;
            if (subtasks.size() >= 200) break;
        }
        if (subtasks.isEmpty()) node.remove("subtasks");
    }

    private void validateList(List<GroupRecord> groups, Long listId) {
        if (listId == null) return;
        if (groups.stream().noneMatch(group -> group.id() == listId)) {
            throw new ValidationException("清单不存在");
        }
    }

    private String listName(List<GroupRecord> groups, Long groupId) {
        if (groupId == null) return "未分类";
        return groups.stream()
            .filter(group -> group.id() == groupId)
            .map(GroupRecord::title)
            .findFirst()
            .orElse("未分类");
    }

    private int priorityRank(String priority) {
        return switch (priority) {
            case "high" -> 3;
            case "medium" -> 2;
            case "low" -> 1;
            default -> 0;
        };
    }

    private boolean isImportantPriority(String priority) {
        return "high".equals(priority) || "medium".equals(priority);
    }

    private OffsetDateTime parseFilterInstant(String value, boolean endOfDay) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException ignored) {
            try {
                LocalDate date = LocalDate.parse(value);
                ZonedDateTime zoned = date.atStartOfDay(ZoneId.systemDefault());
                if (endOfDay) zoned = zoned.plusDays(1).minusNanos(1);
                return zoned.toOffsetDateTime();
            } catch (DateTimeParseException exception) {
                throw new ValidationException("日期筛选必须使用 ISO 8601 日期或时间格式");
            }
        }
    }

    private OffsetDateTime parseDue(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }

    private String advanceDue(String dueAt, String recurrence) {
        OffsetDateTime due = parseDue(dueAt);
        if (due == null) return dueAt;
        return switch (recurrence) {
            case "daily" -> due.plusDays(1).toString();
            case "weekdays" -> {
                OffsetDateTime next = due.plusDays(1);
                while (next.getDayOfWeek() == DayOfWeek.SATURDAY || next.getDayOfWeek() == DayOfWeek.SUNDAY) {
                    next = next.plusDays(1);
                }
                yield next.toString();
            }
            case "weekly" -> due.plusWeeks(1).toString();
            case "monthly" -> due.plusMonths(1).toString();
            case "yearly" -> due.plusYears(1).toString();
            default -> dueAt;
        };
    }

    private TaskRecord readTask(JsonNode node) {
        String rawStatus = node.path("status").asText("todo");
        String status = STATUSES.contains(rawStatus) ? rawStatus : "todo";
        String rawPriority = node.path("priority").asText("none");
        String priority = PRIORITIES.contains(rawPriority) ? rawPriority : "none";
        String rawRecurrence = node.path("recurrence").asText("none");
        String recurrence = RECURRENCES.contains(rawRecurrence) ? rawRecurrence : "none";
        String dueAt = node.path("dueAt").asText(null);
        List<String> tags = new ArrayList<>();
        if (node.path("tags").isArray()) node.path("tags").forEach(tag -> tags.add(tag.asText()));
        List<SubtaskView> subtasks = new ArrayList<>();
        if (node.path("subtasks").isArray()) {
            node.path("subtasks").forEach(subtask -> subtasks.add(new SubtaskView(
                subtask.path("id").asLong(),
                subtask.path("text").asText(""),
                subtask.path("done").asBoolean(false)
            )));
        }
        return new TaskRecord(
            node.path("id").asLong(),
            node.path("text").asText(""),
            status,
            node.has("groupId") ? node.path("groupId").asLong() : null,
            priority,
            node.has("important") ? node.path("important").asBoolean() : isImportantPriority(priority),
            dueAt,
            recurrence,
            tags,
            subtasks,
            node.path("notes").asText(null),
            node
        );
    }

    private List<GroupRecord> groups(JsonNode groups) {
        List<GroupRecord> parsed = new ArrayList<>();
        for (JsonNode group : groups) {
            long id = group.path("id").asLong();
            if (id > 0) parsed.add(new GroupRecord(id, group.path("title").asText("清单")));
        }
        return parsed;
    }

    private static String itemsKey(long widgetId) {
        return "todo-" + widgetId + "-items";
    }

    private static String groupsKey(long widgetId) {
        return "todo-" + widgetId + "-groups";
    }

    private Object lock(UUID userId) {
        return userLocks.computeIfAbsent(userId, ignored -> new Object());
    }

    public record TodoFilter(
        Long projectId,
        Long widgetId,
        String status,
        String priority,
        Long listId,
        String tag,
        String dueFrom,
        String dueTo,
        Boolean includeCompleted
    ) {
    }

    public record CreateCommand(
        Long widgetId,
        Long projectId,
        String title,
        String status,
        String priority,
        Boolean important,
        String dueAt,
        String recurrence,
        List<String> tags,
        JsonNode subtasks,
        Long listId,
        String notes
    ) {
    }

    public record ListView(
        long widgetId,
        long projectId,
        String projectName,
        long listId,
        String name,
        int taskCount
    ) {
    }

    public record TaskView(
        long widgetId,
        long projectId,
        String projectName,
        long id,
        Long listId,
        String listName,
        String title,
        String status,
        String priority,
        boolean important,
        String dueAt,
        String recurrence,
        List<String> tags,
        List<SubtaskView> subtasks,
        String notes
    ) {
    }

    public record SubtaskView(long id, String text, boolean done) {
    }

    private record WidgetRef(long id, long projectId) {
    }

    private record GroupRecord(long id, String title) {
    }

    private record TaskRecord(
        long id,
        String text,
        String status,
        Long groupId,
        String priority,
        boolean important,
        String dueAt,
        String recurrence,
        List<String> tags,
        List<SubtaskView> subtasks,
        String notes,
        JsonNode node
    ) {
    }

    private final class Workspace {
        private final Map<String, String> records;
        private final Map<Long, String> projectNames;
        private final List<WidgetRef> widgets;

        private Workspace(Map<String, String> records, Map<Long, String> projectNames, List<WidgetRef> widgets) {
            this.records = records;
            this.projectNames = projectNames;
            this.widgets = widgets;
        }

        private List<WidgetRef> widgets() {
            return widgets;
        }

        private String projectName(long projectId) {
            return projectNames.getOrDefault(projectId, "未命名项目");
        }

        private ArrayNode rawTasks(long widgetId) {
            return parseArray(records.get(itemsKey(widgetId)));
        }

        private ArrayNode rawGroups(long widgetId) {
            return parseArray(records.get(groupsKey(widgetId)));
        }

        private List<TaskRecord> tasks(long widgetId) {
            List<TaskRecord> tasks = new ArrayList<>();
            for (JsonNode node : rawTasks(widgetId)) {
                if (node.isObject() && !node.path("text").asText("").isBlank()) tasks.add(readTask(node));
            }
            return tasks;
        }

        private List<GroupRecord> groups(long widgetId) {
            return TodoApplicationService.this.groups(rawGroups(widgetId));
        }
    }
}
