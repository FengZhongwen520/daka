<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { selectedProjectId } from '../store'
import { addWidget, getWidgets } from '../db'
import type { WidgetInstance } from '../db'
import { getCloudToken, getItem, refreshCloudStorage, setItem, storageMode } from '../storage'
import { subscribeRealtime } from '../services/realtime'
import { askConfirm, notify } from '../utils/feedback'
import {
  PRIORITY_LABEL,
  RECURRENCE_LABEL,
  RECURRENCE_OPTIONS,
  advanceDueAt,
  compareTodoByDue,
  formatDueAt,
  fromDateTimeLocal,
  isImportant,
  normalizeTodoGroup,
  normalizeTodoItem,
  toDateTimeLocal,
  type TodoGroup,
  type TodoItem,
  type TodoPriority,
  type TodoQuadrant,
  type TodoRecurrence,
  type TodoSubtask,
  type TodoStatus,
  type TodoViewMode,
} from './content_component/todo/model'

type SmartScope = 'all' | 'today' | 'week' | 'overdue' | 'done'
type Scope = SmartScope | `list:${number}:${number}`
type StatusFilter = 'all' | 'todo' | 'doing'
type QuickEditorKind = 'due' | 'priority' | 'recurrence'
type TaskGroup = TodoGroup & { widgetId: number }

interface TodoSource {
  widgetId: number
  items: TodoItem[]
  groups: TaskGroup[]
}

interface PageTask extends TodoItem {
  widgetId: number
  key: string
}

interface PageList extends TaskGroup {
  key: string
}

interface DetailDraft {
  taskKey: string
  widgetId: number
  text: string
  priority: TodoPriority
  important: boolean
  quadrant: TodoQuadrant
  dueAtLocal: string
  recurrence: TodoRecurrence
  tagsText: string
  groupId: number | 'none'
  notes: string
  subtasks: TodoSubtask[]
}

interface TaskSection {
  key: string
  title: string
  sourceLabel: string
  tasks: PageTask[]
}

interface TimelineColumn {
  key: string
  label: string
  sublabel: string
  tasks: PageTask[]
}

interface QuadrantColumn {
  key: TodoQuadrant
  title: string
  hint: string
  tasks: PageTask[]
}

interface QuickEditorState {
  taskKey: string
  kind: QuickEditorKind
  x: number
  y: number
}

interface QuickEditorOption {
  label: string
  value: string
  active: boolean
}

const sources = ref<TodoSource[]>([])
const loading = ref(true)
const loadError = ref('')
const activeScope = ref<Scope>('all')
const viewMode = ref<TodoViewMode>('list')
const quadrantListKey = ref('all')
const quadrantDraggingKey = ref<string | null>(null)
const quadrantDragOver = ref<TodoQuadrant | null>(null)
const openQuadrantAdd = ref<TodoQuadrant | null>(null)
const quadrantDrafts = ref<Record<TodoQuadrant, string>>({
  do: '',
  plan: '',
  delegate: '',
  later: '',
})
const search = ref('')
const statusFilter = ref<StatusFilter>('all')
const priorityFilter = ref<TodoPriority | 'all'>('all')
const tagFilter = ref('')
const selectedTaskKey = ref<string | null>(null)
const selectedKeys = ref<Set<string>>(new Set())
const quickTitle = ref('')
const quickPriority = ref<TodoPriority>('none')
const quickDueLocal = ref('')
const quickListKey = ref('none')
const quickInput = ref<HTMLInputElement>()
const pageRef = ref<HTMLElement>()
const tagFieldRef = ref<HTMLElement>()
const newListTitle = ref('')
const showNewList = ref(false)
const mobileScopeOpen = ref(false)
const editingListKey = ref('')
const listTitleDraft = ref('')
const editingTaskKey = ref('')
const inlineTitleDraft = ref('')
const newSubtask = ref('')
const detailDraft = ref<DetailDraft | null>(null)
const tagAssistOpen = ref(false)
const quickEditor = ref<QuickEditorState | null>(null)
let stopTodoRealtime: (() => void) | null = null
let loadSequence = 0

const PROGRAMMER_TAGS = [
  '前端', '后端', '接口', '数据库', 'Bug', '需求', '文档', '测试',
  '联调', '上线', '部署', '重构', '性能', '安全', 'UI', '紧急',
]

const SMART_TAG_RULES: Array<{ tag: string; words: string[] }> = [
  { tag: 'Bug', words: ['bug', '修复', '报错', '异常', '故障', '崩溃'] },
  { tag: '前端', words: ['前端', 'vue', 'react', 'css', '页面', '组件'] },
  { tag: '后端', words: ['后端', 'java', '服务端', 'server', 'api'] },
  { tag: '接口', words: ['接口', 'api', '联调'] },
  { tag: '数据库', words: ['数据库', 'sql', 'mysql', 'redis', '查询'] },
  { tag: '测试', words: ['测试', '用例', '回归', '验证'] },
  { tag: '文档', words: ['文档', 'readme', '说明', '方案'] },
  { tag: '性能', words: ['性能', '优化', '卡顿', '加载', '内存'] },
  { tag: '安全', words: ['安全', '权限', '鉴权', '加密', '漏洞'] },
  { tag: '上线', words: ['上线', '发布', '部署', 'release'] },
  { tag: '紧急', words: ['紧急', '尽快', '今天', '马上'] },
]

const allTasks = computed<PageTask[]>(() => sources.value.flatMap(source => (
  source.items.map(item => ({
    ...item,
    widgetId: source.widgetId,
    key: taskKey(source.widgetId, item.id),
  }))
)))

const lists = computed<PageList[]>(() => sources.value.flatMap(source => (
  source.groups.map(group => ({
    ...group,
    widgetId: source.widgetId,
    key: listKey(source.widgetId, group.id),
  }))
)))

const listsByKey = computed(() => new Map(lists.value.map(list => [list.key, list])))
const sourceCount = computed(() => sources.value.length)
const availableTags = computed(() => (
  [...new Set(allTasks.value.flatMap(task => task.tags))]
    .sort((left, right) => left.localeCompare(right, 'zh-CN'))
))

const scopeCounts = computed(() => ({
  all: allTasks.value.filter(task => task.status !== 'done').length,
  today: allTasks.value.filter(task => task.status !== 'done' && isDueToday(task)).length,
  week: allTasks.value.filter(task => task.status !== 'done' && isDueThisWeek(task)).length,
  overdue: allTasks.value.filter(task => task.status !== 'done' && isOverdue(task)).length,
  done: allTasks.value.filter(task => task.status === 'done').length,
}))

const scopeTasks = computed(() => {
  const scope = activeScope.value
  if (scope === 'done') return allTasks.value.filter(task => task.status === 'done')
  const active = allTasks.value.filter(task => task.status !== 'done')
  if (scope === 'today') return active.filter(isDueToday)
  if (scope === 'week') return active.filter(isDueThisWeek)
  if (scope === 'overdue') return active.filter(isOverdue)
  if (scope.startsWith('list:')) {
    const [, widgetIdText, groupIdText] = scope.split(':')
    const widgetId = Number(widgetIdText)
    const groupId = Number(groupIdText)
    return active.filter(task => task.widgetId === widgetId && task.groupId === groupId)
  }
  return active
})

const visibleTasks = computed(() => {
  const query = search.value.trim().toLowerCase()
  return scopeTasks.value
    .filter(task => {
      if (statusFilter.value !== 'all' && task.status !== statusFilter.value) return false
      if (priorityFilter.value !== 'all' && task.priority !== priorityFilter.value) return false
      if (tagFilter.value && !task.tags.some(tag => tag.toLowerCase() === tagFilter.value.toLowerCase())) return false
      if (!query) return true
      const tags = task.tags.join(' ').toLowerCase()
      const notes = task.notes?.toLowerCase() ?? ''
      return task.text.toLowerCase().includes(query) || tags.includes(query) || notes.includes(query)
    })
    .sort((left, right) => {
      if (left.status === 'done' && right.status !== 'done') return 1
      if (left.status !== 'done' && right.status === 'done') return -1
      return compareTodoByDue(left, right)
    })
})

const quadrantTasks = computed(() => {
  if (quadrantListKey.value === 'all') return visibleTasks.value
  const [widgetIdText, groupIdText] = quadrantListKey.value.split(':')
  const widgetId = Number(widgetIdText)
  const groupId = Number(groupIdText)
  return visibleTasks.value.filter(task => task.widgetId === widgetId && task.groupId === groupId)
})

const groupedTasks = computed<TaskSection[]>(() => {
  const sections = new Map<string, TaskSection>()
  for (const task of visibleTasks.value) {
    const list = task.groupId == null ? null : listsByKey.value.get(listKey(task.widgetId, task.groupId))
    const sectionKey = list?.key ?? `uncategorized:${task.widgetId}`
    let section = sections.get(sectionKey)
    if (!section) {
      section = {
        key: sectionKey,
        title: list?.title ?? '未分类',
        sourceLabel: sourceCount.value > 1 ? `组件 #${task.widgetId}` : '',
        tasks: [],
      }
      sections.set(sectionKey, section)
    }
    section.tasks.push(task)
  }
  return [...sections.values()]
})

const selectedTask = computed(() => (
  selectedTaskKey.value
    ? allTasks.value.find(task => task.key === selectedTaskKey.value) ?? null
    : null
))
const selectedCount = computed(() => selectedKeys.value.size)
const allVisibleSelected = computed(() => (
  visibleTasks.value.length > 0
  && visibleTasks.value.every(task => selectedKeys.value.has(task.key))
))
const currentScopeTitle = computed(() => {
  const scope = activeScope.value
  if (scope === 'all') return '全部待办'
  if (scope === 'today') return '今天'
  if (scope === 'week') return '本周计划'
  if (scope === 'overdue') return '已逾期'
  if (scope === 'done') return '已完成'
  return listsByKey.value.get(scope.slice(5))?.title ?? '清单'
})

const timelineColumns = computed<TimelineColumn[]>(() => {
  const today = startOfDay(new Date())
  const columns: TimelineColumn[] = [
    { key: 'overdue', label: '逾期', sublabel: '尽快处理', tasks: [] },
  ]
  for (let offset = 0; offset < 7; offset += 1) {
    const date = new Date(today)
    date.setDate(date.getDate() + offset)
    columns.push({
      key: dayKey(date),
      label: offset === 0 ? '今天' : date.toLocaleDateString('zh-CN', { weekday: 'short' }),
      sublabel: date.toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' }),
      tasks: [],
    })
  }
  const later: TimelineColumn = { key: 'later', label: '以后', sublabel: '超过 7 天', tasks: [] }
  const undated: TimelineColumn = { key: 'undated', label: '未排期', sublabel: '待安排', tasks: [] }

  for (const task of visibleTasks.value) {
    const due = task.dueAt ? new Date(task.dueAt) : null
    if (!due || Number.isNaN(due.getTime())) {
      undated.tasks.push(task)
      continue
    }
    if (due.getTime() < today.getTime()) {
      columns[0].tasks.push(task)
      continue
    }
    const column = columns.find(candidate => candidate.key === dayKey(due))
    if (column) column.tasks.push(task)
    else later.tasks.push(task)
  }
  return [...columns, later, undated]
})

const quadrants = computed<QuadrantColumn[]>(() => {
  return [
    {
      key: 'do',
      title: '重要且紧急',
      hint: '立即处理',
      tasks: quadrantTasks.value.filter(task => task.quadrant === 'do'),
    },
    {
      key: 'plan',
      title: '重要不紧急',
      hint: '安排时间',
      tasks: quadrantTasks.value.filter(task => task.quadrant === 'plan'),
    },
    {
      key: 'delegate',
      title: '紧急不重要',
      hint: '快速处理或委托',
      tasks: quadrantTasks.value.filter(task => task.quadrant === 'delegate'),
    },
    {
      key: 'later',
      title: '不重要不紧急',
      hint: '有空再做',
      tasks: quadrantTasks.value.filter(task => task.quadrant === 'later'),
    },
  ]
})

const focusTasks = computed(() => (
  allTasks.value
    .filter(task => task.status !== 'done' && (isImportant(task) || isOverdue(task)))
    .sort(compareTodoByDue)
    .slice(0, 4)
))

const detailSubtaskLabel = computed(() => {
  const subtasks = detailDraft.value?.subtasks ?? []
  if (subtasks.length === 0) return '0/0'
  return `${subtasks.filter(subtask => subtask.done).length}/${subtasks.length}`
})

const detailLists = computed(() => {
  if (!detailDraft.value) return []
  return sources.value.find(source => source.widgetId === detailDraft.value?.widgetId)?.groups ?? []
})

const quickListOptions = computed(() => lists.value)
const smartDuePresets = computed(() => buildSmartDuePresets())
const draftTags = computed(() => parseTags(detailDraft.value?.tagsText ?? ''))
const smartTagSuggestions = computed(() => {
  const draft = detailDraft.value
  if (!draft) return []
  const source = `${draft.text} ${draft.notes}`.toLowerCase()
  const selected = new Set(draftTags.value)
  return SMART_TAG_RULES
    .filter(rule => rule.words.some(word => source.includes(word.toLowerCase())))
    .map(rule => rule.tag)
    .filter(tag => !selected.has(tag))
    .slice(0, 5)
})
const commonTagSuggestions = computed(() => {
  const selected = new Set([...draftTags.value, ...smartTagSuggestions.value])
  return PROGRAMMER_TAGS.filter(tag => !selected.has(tag)).slice(0, 12)
})
const quickEditorTask = computed(() => (
  quickEditor.value
    ? allTasks.value.find(task => task.key === quickEditor.value?.taskKey) ?? null
    : null
))
const quickEditorTitle = computed(() => {
  if (quickEditor.value?.kind === 'due') return '快捷设置时间'
  if (quickEditor.value?.kind === 'priority') return '选择优先级'
  if (quickEditor.value?.kind === 'recurrence') return '设置重复规则'
  return ''
})
const quickEditorOptions = computed<QuickEditorOption[]>(() => {
  const task = quickEditorTask.value
  const kind = quickEditor.value?.kind
  if (!task || !kind) return []
  if (kind === 'due') {
    return [
      ...smartDuePresets.value.map(preset => ({
        label: preset.label,
        value: preset.value,
        active: toDateTimeLocal(task.dueAt) === preset.value,
      })),
      { label: '清除时间', value: '', active: !task.dueAt },
    ]
  }
  if (kind === 'priority') {
    return (['none', 'low', 'medium', 'high'] as TodoPriority[]).map(priority => ({
      label: PRIORITY_LABEL[priority],
      value: priority,
      active: task.priority === priority,
    }))
  }
  return RECURRENCE_OPTIONS.map(option => ({
    label: option.label,
    value: option.value,
    active: task.recurrence === option.value,
  }))
})

function taskKey(widgetId: number, taskId: number): string {
  return `${widgetId}:${taskId}`
}

function listKey(widgetId: number, groupId: number): string {
  return `${widgetId}:${groupId}`
}

function scopeForKey(widgetId: number, groupId: number): Scope {
  return `list:${widgetId}:${groupId}`
}

function parseTaskKey(value: string): { widgetId: number; taskId: number } | null {
  const [widgetIdText, taskIdText] = value.split(':')
  const widgetId = Number(widgetIdText)
  const taskId = Number(taskIdText)
  return Number.isInteger(widgetId) && Number.isInteger(taskId) ? { widgetId, taskId } : null
}

function findTask(value: string): { source: TodoSource; task: TodoItem } | null {
  const parsed = parseTaskKey(value)
  if (!parsed) return null
  const source = sources.value.find(candidate => candidate.widgetId === parsed.widgetId)
  const task = source?.items.find(candidate => candidate.id === parsed.taskId)
  return source && task ? { source, task } : null
}

function nextTaskId(source: TodoSource): number {
  return source.items.reduce((max, task) => Math.max(max, task.id), 0) + 1
}

function nextGroupId(source: TodoSource): number {
  return source.groups.reduce((max, group) => Math.max(max, group.id), 0) + 1
}

function saveSource(widgetId: number) {
  const source = sources.value.find(candidate => candidate.widgetId === widgetId)
  if (!source) return
  setItem(`todo-${widgetId}-items`, JSON.stringify(source.items.map(task => ({
    ...task,
  }))))
  setItem(`todo-${widgetId}-groups`, JSON.stringify(source.groups.map(group => ({
    id: group.id,
    title: group.title,
    collapsed: group.collapsed,
  }))))
}

function listNameForTask(task: PageTask): string {
  if (task.groupId == null) return '未分类'
  return listsByKey.value.get(listKey(task.widgetId, task.groupId))?.title ?? '未分类'
}

watch(lists, (nextLists) => {
  if (
    quadrantListKey.value !== 'all'
    && !nextLists.some(list => list.key === quadrantListKey.value)
  ) {
    quadrantListKey.value = 'all'
  }
})

function setTaskQuadrant(taskKeyValue: string, quadrant: TodoQuadrant): boolean {
  const found = findTask(taskKeyValue)
  if (!found || found.task.quadrant === quadrant) return false
  found.task.quadrant = quadrant
  found.task.important = quadrant === 'do' || quadrant === 'plan'
  found.task.updatedAt = new Date().toISOString()
  saveSource(found.source.widgetId)
  if (selectedTaskKey.value === taskKeyValue && detailDraft.value) {
    detailDraft.value.quadrant = quadrant
    detailDraft.value.important = found.task.important
  }
  return true
}

function startQuadrantDrag(event: DragEvent, task: PageTask) {
  quadrantDraggingKey.value = task.key
  quadrantDragOver.value = null
  if (!event.dataTransfer) return
  event.dataTransfer.effectAllowed = 'move'
  event.dataTransfer.setData('text/plain', task.key)
}

function setQuadrantDragOver(event: DragEvent, quadrant: TodoQuadrant) {
  event.preventDefault()
  if (!quadrantDraggingKey.value) return
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
  quadrantDragOver.value = quadrant
}

function clearQuadrantDragOver(event: DragEvent, quadrant: TodoQuadrant) {
  const container = event.currentTarget as HTMLElement | null
  const related = event.relatedTarget as Node | null
  if (related && container?.contains(related)) return
  if (quadrantDragOver.value === quadrant) quadrantDragOver.value = null
}

function dropTaskOnQuadrant(event: DragEvent, quadrant: TodoQuadrant) {
  event.preventDefault()
  const taskKeyValue = event.dataTransfer?.getData('text/plain') || quadrantDraggingKey.value
  if (taskKeyValue) setTaskQuadrant(taskKeyValue, quadrant)
  endQuadrantDrag()
}

function endQuadrantDrag() {
  quadrantDraggingKey.value = null
  quadrantDragOver.value = null
}

function beginQuadrantAdd(quadrant: TodoQuadrant) {
  if (activeScope.value === 'done') setScope('all')
  statusFilter.value = 'all'
  openQuadrantAdd.value = quadrant
  void nextTick(() => {
    document.querySelector<HTMLInputElement>(`[data-quadrant-add-input="${quadrant}"]`)?.focus()
  })
}

function cancelQuadrantAdd(quadrant: TodoQuadrant) {
  quadrantDrafts.value[quadrant] = ''
  if (openQuadrantAdd.value === quadrant) openQuadrantAdd.value = null
}

function resolveQuadrantTarget(): { source: TodoSource; groupId?: number } | null {
  if (sources.value.length === 0) return null

  const preferredKey = quadrantListKey.value !== 'all'
    ? quadrantListKey.value
    : activeScope.value.startsWith('list:')
      ? activeScope.value.slice(5)
      : quickListKey.value !== 'none'
        ? quickListKey.value
        : ''

  if (preferredKey) {
    const [widgetIdText, groupIdText] = preferredKey.split(':')
    const widgetId = Number(widgetIdText)
    const groupId = Number(groupIdText)
    const source = sources.value.find(candidate => candidate.widgetId === widgetId)
    if (source && Number.isInteger(groupId)) return { source, groupId }
  }

  return { source: sources.value[0] }
}

async function createQuadrantTask(quadrant: TodoQuadrant) {
  const text = quadrantDrafts.value[quadrant].trim()
  if (!text) {
    document.querySelector<HTMLInputElement>(`[data-quadrant-add-input="${quadrant}"]`)?.focus()
    return
  }
  if (sources.value.length === 0) await loadPage()

  const target = resolveQuadrantTarget()
  if (!target) {
    notify('当前项目还没有可用的待办组件', 'warning')
    return
  }

  const now = new Date().toISOString()
  target.source.items.push({
    id: nextTaskId(target.source),
    text,
    status: 'todo',
    groupId: target.groupId,
    priority: 'none',
    important: quadrant === 'do' || quadrant === 'plan',
    quadrant,
    tags: [],
    recurrence: 'none',
    subtasks: [],
    createdAt: now,
    updatedAt: now,
  })
  saveSource(target.source.widgetId)
  quadrantDrafts.value[quadrant] = ''
  notify('任务已添加', 'success')
  await nextTick()
  document.querySelector<HTMLInputElement>(`[data-quadrant-add-input="${quadrant}"]`)?.focus()
}

function loadSource(widgetId: number): TodoSource {
  let items: TodoItem[] = []
  let groups: TaskGroup[] = []
  try {
    const parsedItems = JSON.parse(getItem(`todo-${widgetId}-items`) || '[]')
    if (Array.isArray(parsedItems)) {
      items = parsedItems.flatMap((item, index) => {
        const normalized = normalizeTodoItem(item, index + 1)
        return normalized ? [normalized] : []
      })
    }
  } catch { /* Keep this source empty when its payload is malformed. */ }
  try {
    const parsedGroups = JSON.parse(getItem(`todo-${widgetId}-groups`) || '[]')
    if (Array.isArray(parsedGroups)) {
      groups = parsedGroups.flatMap((group) => {
        const normalized = normalizeTodoGroup(group)
        return normalized ? [{ ...normalized, widgetId }] : []
      })
    }
  } catch { /* Keep this source empty when its payload is malformed. */ }
  return { widgetId, items, groups }
}

async function loadSources(widgets: WidgetInstance[]) {
  sources.value = widgets
    .filter(widget => widget.type === 'todo' && widget.id != null)
    .map(widget => loadSource(widget.id!))
}

async function loadPage() {
  const sequence = ++loadSequence
  loading.value = true
  loadError.value = ''
  try {
    if (!selectedProjectId.value) {
      sources.value = []
      return
    }
    let widgets = await getWidgets(selectedProjectId.value)
    let todoWidgets = widgets.filter(widget => widget.type === 'todo' && widget.id != null)
    if (todoWidgets.length === 0) {
      const widgetId = await addWidget('todo', 48, 80, selectedProjectId.value)
      setItem(`todo-${widgetId}-items`, '[]')
      setItem(`todo-${widgetId}-groups`, '[]')
      widgets = [...widgets, {
        id: widgetId,
        type: 'todo',
        x: 48,
        y: 80,
        projectId: selectedProjectId.value,
        zIndex: widgets.length + 1,
      }]
      todoWidgets = widgets.filter(widget => widget.type === 'todo' && widget.id != null)
    }
    if (sequence === loadSequence) await loadSources(todoWidgets)
  } catch (reason) {
    loadError.value = reason instanceof Error ? reason.message : '待办数据加载失败'
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}

async function reloadFromCloud() {
  if (storageMode.value !== 'cloud' || !getCloudToken()) return
  await refreshCloudStorage()
  if (!selectedProjectId.value) return
  const widgets = await getWidgets(selectedProjectId.value)
  await loadSources(widgets)
}

function startOfDay(value: Date): Date {
  const result = new Date(value)
  result.setHours(0, 0, 0, 0)
  return result
}

function dayKey(value: Date): string {
  const year = value.getFullYear()
  const month = String(value.getMonth() + 1).padStart(2, '0')
  const day = String(value.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

function taskDueDate(task: PageTask): Date | null {
  if (!task.dueAt) return null
  const due = new Date(task.dueAt)
  return Number.isNaN(due.getTime()) ? null : due
}

function isOverdue(task: PageTask): boolean {
  const due = taskDueDate(task)
  return !!due && due.getTime() < Date.now()
}

function isDueToday(task: PageTask): boolean {
  const due = taskDueDate(task)
  const today = startOfDay(new Date())
  if (!due || due < today) return false
  const tomorrow = new Date(today)
  tomorrow.setDate(tomorrow.getDate() + 1)
  return due < tomorrow
}

function isDueThisWeek(task: PageTask): boolean {
  const due = taskDueDate(task)
  if (!due) return false
  const today = startOfDay(new Date())
  const weekdayOffset = (today.getDay() + 6) % 7
  const weekStart = new Date(today)
  weekStart.setDate(weekStart.getDate() - weekdayOffset)
  const weekEnd = new Date(weekStart)
  weekEnd.setDate(weekEnd.getDate() + 7)
  return due >= weekStart && due < weekEnd
}

function setScope(scope: Scope) {
  activeScope.value = scope
  selectedTaskKey.value = null
  detailDraft.value = null
  selectedKeys.value = new Set()
  mobileScopeOpen.value = false
  if (scope.startsWith('list:')) {
    quickListKey.value = scope.slice(5)
  }
}

function clearFilters() {
  search.value = ''
  statusFilter.value = 'all'
  priorityFilter.value = 'all'
  tagFilter.value = ''
}

function buildSmartDuePresets(): Array<{ key: string; label: string; value: string }> {
  const now = new Date()
  const laterToday = new Date(now)
  let laterLabel = '今天 18:00'
  if (now.getHours() < 18) {
    laterToday.setHours(18, 0, 0, 0)
  } else {
    laterToday.setTime(now.getTime() + 2 * 60 * 60 * 1000)
    laterLabel = '2 小时后'
  }
  const tomorrow = new Date(now)
  tomorrow.setDate(tomorrow.getDate() + 1)
  tomorrow.setHours(9, 0, 0, 0)
  const nextMonday = new Date(now)
  const delta = ((1 - nextMonday.getDay() + 7) % 7) || 7
  nextMonday.setDate(nextMonday.getDate() + delta)
  nextMonday.setHours(9, 0, 0, 0)
  return [
    { key: 'today', label: laterLabel, value: toDateTimeLocal(laterToday.toISOString()) },
    { key: 'tomorrow', label: '明天 09:00', value: toDateTimeLocal(tomorrow.toISOString()) },
    { key: 'monday', label: '下周一 09:00', value: toDateTimeLocal(nextMonday.toISOString()) },
  ]
}

function setDraftDue(value: string) {
  if (detailDraft.value) detailDraft.value.dueAtLocal = value
}

function parseTags(value: string): string[] {
  return [...new Set(
    value
      .split(/[,，\n#]+/)
      .map(tag => tag.trim())
      .filter(Boolean),
  )]
}

function addDraftTag(tag: string) {
  const draft = detailDraft.value
  if (!draft) return
  draft.tagsText = [...new Set([...parseTags(draft.tagsText), tag])].join('，')
}

function removeDraftTag(tag: string) {
  const draft = detailDraft.value
  if (!draft) return
  draft.tagsText = parseTags(draft.tagsText).filter(item => item !== tag).join('，')
}

function openQuickEditor(event: MouseEvent, task: PageTask, kind: QuickEditorKind) {
  event.preventDefault()
  event.stopPropagation()
  const rect = (event.currentTarget as HTMLElement).getBoundingClientRect()
  const width = 190
  const x = Math.min(window.innerWidth - width - 10, Math.max(10, rect.left))
  const y = Math.min(window.innerHeight - 220, rect.bottom + 7)
  quickEditor.value = { taskKey: task.key, kind, x, y }
}

function closeQuickEditor() {
  quickEditor.value = null
}

function applyQuickEditor(value: string) {
  const editor = quickEditor.value
  if (!editor) return
  const found = findTask(editor.taskKey)
  if (!found) {
    closeQuickEditor()
    return
  }
  if (editor.kind === 'due') {
    found.task.dueAt = fromDateTimeLocal(value)
  } else if (editor.kind === 'priority') {
    const priority = value as TodoPriority
    found.task.priority = priority
    found.task.important = priority === 'high' || priority === 'medium'
  } else {
    found.task.recurrence = value as TodoRecurrence
  }
  found.task.updatedAt = new Date().toISOString()
  saveSource(found.source.widgetId)
  closeQuickEditor()
  if (selectedTaskKey.value === editor.taskKey) {
    void nextTick(() => {
      const task = allTasks.value.find(candidate => candidate.key === editor.taskKey)
      if (task) openDetail(task)
    })
  }
}

function filterByTag(tag: string) {
  tagFilter.value = tag
}

function onTagFieldFocusOut(event: FocusEvent) {
  const next = event.relatedTarget as Node | null
  if (!next || !tagFieldRef.value?.contains(next)) {
    tagAssistOpen.value = false
  }
}

function toggleInlineSubtask(task: PageTask, subtaskId: number) {
  const found = findTask(task.key)
  const subtask = found?.task.subtasks.find(item => item.id === subtaskId)
  if (!found || !subtask) return
  subtask.done = !subtask.done
  found.task.updatedAt = new Date().toISOString()
  saveSource(found.source.widgetId)
  if (selectedTaskKey.value === task.key) {
    void nextTick(() => {
      const updated = allTasks.value.find(candidate => candidate.key === task.key)
      if (updated) openDetail(updated)
    })
  }
}

async function createTask() {
  const text = quickTitle.value.trim()
  if (!text) {
    quickInput.value?.focus()
    return
  }
  if (sources.value.length === 0) await loadPage()
  if (sources.value.length === 0) return

  let targetSource = sources.value[0]
  let groupId: number | undefined
  if (quickListKey.value !== 'none') {
    const [widgetIdText, groupIdText] = quickListKey.value.split(':')
    const widgetId = Number(widgetIdText)
    const candidate = sources.value.find(source => source.widgetId === widgetId)
    if (candidate) {
      targetSource = candidate
      groupId = Number(groupIdText)
    }
  }

  const now = new Date().toISOString()
  const task: TodoItem = {
    id: nextTaskId(targetSource),
    text,
    status: 'todo',
    groupId,
    priority: quickPriority.value,
    important: quickPriority.value === 'high' || quickPriority.value === 'medium',
    quadrant: 'later',
    tags: [],
    dueAt: fromDateTimeLocal(quickDueLocal.value),
    recurrence: 'none',
    subtasks: [],
    createdAt: now,
    updatedAt: now,
  }
  targetSource.items.push(task)
  saveSource(targetSource.widgetId)
  quickTitle.value = ''
  quickDueLocal.value = ''
  await nextTick()
  openDetail(allTasks.value.find(candidate => (
    candidate.widgetId === targetSource.widgetId && candidate.id === task.id
  )) ?? null)
  quickInput.value?.focus()
}

function startNewList() {
  showNewList.value = true
  nextTick(() => {
    document.querySelector<HTMLInputElement>('[data-new-list-input]')?.focus()
  })
}

function addList() {
  const title = newListTitle.value.trim()
  if (!title || sources.value.length === 0) return
  const source = sources.value[0]
  const id = nextGroupId(source)
  source.groups.push({ id, title, collapsed: false, widgetId: source.widgetId })
  saveSource(source.widgetId)
  newListTitle.value = ''
  showNewList.value = false
  setScope(scopeForKey(source.widgetId, id))
}

function startListRename(list: PageList) {
  editingListKey.value = list.key
  listTitleDraft.value = list.title
  nextTick(() => {
    document.querySelector<HTMLInputElement>(`[data-list-title-input="${list.key}"]`)?.focus()
  })
}

function saveListTitle(list: PageList) {
  const title = listTitleDraft.value.trim()
  const source = sources.value.find(candidate => candidate.widgetId === list.widgetId)
  const group = source?.groups.find(candidate => candidate.id === list.id)
  if (group && title) {
    group.title = title
    saveSource(list.widgetId)
  }
  editingListKey.value = ''
}

function openDetail(task: PageTask | null) {
  if (!task) {
    selectedTaskKey.value = null
    detailDraft.value = null
    return
  }
  selectedTaskKey.value = task.key
  tagAssistOpen.value = false
  mobileScopeOpen.value = false
  detailDraft.value = {
    taskKey: task.key,
    widgetId: task.widgetId,
    text: task.text,
    priority: task.priority,
    important: isImportant(task),
    quadrant: task.quadrant,
    dueAtLocal: toDateTimeLocal(task.dueAt),
    recurrence: task.recurrence,
    tagsText: task.tags.join('，'),
    groupId: task.groupId ?? 'none',
    notes: task.notes ?? '',
    subtasks: task.subtasks.map(subtask => ({ ...subtask })),
  }
  newSubtask.value = ''
  nextTick(keepPageAnchored)
}

function closeDetail() {
  selectedTaskKey.value = null
  detailDraft.value = null
  tagAssistOpen.value = false
  newSubtask.value = ''
}

function saveDetail() {
  const draft = detailDraft.value
  if (!draft) return
  const found = findTask(draft.taskKey)
  const text = draft.text.trim()
  if (!found || !text) return
  const task = found.task
  task.text = text
  task.priority = draft.priority
  task.important = draft.important
  task.quadrant = draft.quadrant
  task.dueAt = fromDateTimeLocal(draft.dueAtLocal)
  task.recurrence = task.dueAt ? draft.recurrence : 'none'
  task.tags = [...new Set(
    draft.tagsText
      .split(/[,，\n#]+/)
      .map(tag => tag.trim())
      .filter(Boolean),
  )].slice(0, 20)
  task.groupId = draft.groupId === 'none' ? undefined : draft.groupId
  task.notes = draft.notes.trim() || undefined
  task.subtasks = draft.subtasks
    .map(subtask => ({ ...subtask, text: subtask.text.trim() }))
    .filter(subtask => subtask.text)
  task.updatedAt = new Date().toISOString()
  saveSource(found.source.widgetId)
  notify('任务已保存', 'success')
}

function addSubtask() {
  const draft = detailDraft.value
  const text = newSubtask.value.trim()
  if (!draft || !text) return
  const id = draft.subtasks.reduce((max, subtask) => Math.max(max, subtask.id), 0) + 1
  draft.subtasks.push({ id, text, done: false })
  newSubtask.value = ''
}

function removeSubtask(id: number) {
  if (!detailDraft.value) return
  detailDraft.value.subtasks = detailDraft.value.subtasks.filter(subtask => subtask.id !== id)
}

function setTaskStatus(taskKeyValue: string, status: TodoStatus): boolean {
  const found = findTask(taskKeyValue)
  if (!found) return false
  const previous = found.task.status
  if (previous === status) return false
  found.task.status = status
  found.task.updatedAt = new Date().toISOString()
  if (previous !== 'done' && found.task.status === 'done') scheduleNextRecurrence(found.source, found.task)
  saveSource(found.source.widgetId)
  if (selectedTaskKey.value === taskKeyValue) {
    void nextTick(() => {
      const updated = allTasks.value.find(candidate => candidate.key === taskKeyValue)
      if (updated) openDetail(updated)
    })
  }
  return true
}

function cycleStatus(task: PageTask) {
  const next = task.status === 'todo' ? 'doing' : task.status === 'doing' ? 'done' : 'todo'
  setTaskStatus(task.key, next)
}

function toggleTaskDone(task: PageTask) {
  const next: TodoStatus = task.status === 'done' ? 'todo' : 'done'
  if (setTaskStatus(task.key, next)) {
    notify(next === 'done' ? '任务已完成' : '任务已恢复为待办', 'success')
  }
}

function scheduleNextRecurrence(source: TodoSource, task: TodoItem) {
  const dueAt = advanceDueAt(task.dueAt, task.recurrence)
  if (!dueAt) return
  const next: TodoItem = {
    ...task,
    id: nextTaskId(source),
    status: 'todo',
    dueAt,
    recurrence: task.recurrence,
    subtasks: task.subtasks.map(subtask => ({ ...subtask, done: false })),
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
  }
  task.recurrence = 'none'
  source.items.push(next)
}

async function deleteTask(task: PageTask) {
  const confirmed = await askConfirm(
    `确定删除“${task.text}”？`,
    '删除任务',
    { confirmText: '删除', danger: true },
  )
  if (!confirmed) return
  const found = findTask(task.key)
  if (!found) return
  found.source.items = found.source.items.filter(candidate => candidate.id !== found.task.id)
  saveSource(found.source.widgetId)
  if (selectedTaskKey.value === task.key) closeDetail()
  toggleTaskSelection(task.key, false)
}

function startInlineEdit(task: PageTask) {
  editingTaskKey.value = task.key
  inlineTitleDraft.value = task.text
  nextTick(() => {
    document.querySelector<HTMLInputElement>(`[data-task-title-input="${task.key}"]`)?.focus()
  })
}

function saveInlineEdit(task: PageTask) {
  const text = inlineTitleDraft.value.trim()
  if (text && editingTaskKey.value === task.key) {
    const found = findTask(task.key)
    if (found) {
      found.task.text = text
      found.task.updatedAt = new Date().toISOString()
      saveSource(found.source.widgetId)
    }
  }
  editingTaskKey.value = ''
}

function toggleTaskSelection(key: string, selected?: boolean) {
  const next = new Set(selectedKeys.value)
  const shouldSelect = selected ?? !next.has(key)
  if (shouldSelect) next.add(key)
  else next.delete(key)
  selectedKeys.value = next
}

function toggleSelectAll() {
  const next = new Set(selectedKeys.value)
  if (allVisibleSelected.value) {
    visibleTasks.value.forEach(task => next.delete(task.key))
  } else {
    visibleTasks.value.forEach(task => next.add(task.key))
  }
  selectedKeys.value = next
}

async function bulkComplete() {
  const targets = [...selectedKeys.value]
  const changedWidgets = new Set<number>()
  for (const key of targets) {
    const found = findTask(key)
    if (!found || found.task.status === 'done') continue
    found.task.status = 'done'
    found.task.updatedAt = new Date().toISOString()
    scheduleNextRecurrence(found.source, found.task)
    changedWidgets.add(found.source.widgetId)
  }
  changedWidgets.forEach(saveSource)
  selectedKeys.value = new Set()
  notify(`已完成 ${targets.length} 项任务`, 'success')
}

function bulkPriority(priority: TodoPriority) {
  const changedWidgets = new Set<number>()
  for (const key of selectedKeys.value) {
    const found = findTask(key)
    if (!found) continue
    found.task.priority = priority
    found.task.important = priority === 'high' || priority === 'medium'
    found.task.updatedAt = new Date().toISOString()
    changedWidgets.add(found.source.widgetId)
  }
  changedWidgets.forEach(saveSource)
}

function onBulkPriorityChange(event: Event) {
  const select = event.target as HTMLSelectElement
  const value = select.value
  select.value = ''
  if (value === 'high' || value === 'medium' || value === 'low' || value === 'none') {
    bulkPriority(value)
  }
}

function statusLabel(status: TodoStatus): string {
  if (status === 'doing') return '进行中'
  if (status === 'done') return '已完成'
  return '待办'
}

async function bulkDelete() {
  const count = selectedKeys.value.size
  const confirmed = await askConfirm(
    `确定删除选中的 ${count} 项任务？`,
    '批量删除',
    { confirmText: '全部删除', danger: true },
  )
  if (!confirmed) return
  const changedWidgets = new Set<number>()
  for (const key of selectedKeys.value) {
    const found = findTask(key)
    if (!found) continue
    found.source.items = found.source.items.filter(task => task.id !== found.task.id)
    changedWidgets.add(found.source.widgetId)
  }
  changedWidgets.forEach(saveSource)
  selectedKeys.value = new Set()
  closeDetail()
}

function onKeydown(event: KeyboardEvent) {
  const target = event.target as HTMLElement | null
  if (target?.closest('input, textarea, select, [contenteditable="true"]')) return
  if (event.key.toLowerCase() === 'n') {
    event.preventDefault()
    quickInput.value?.focus()
    return
  }
  if (event.key === 'Escape') {
    closeQuickEditor()
    selectedKeys.value = new Set()
    closeDetail()
  }
}

function keepPageAnchored() {
  if (pageRef.value) pageRef.value.scrollTop = 0
}

watch(selectedProjectId, () => {
  closeDetail()
  selectedKeys.value = new Set()
  void loadPage()
})

watch(activeScope, scope => {
  if (scope.startsWith('list:')) quickListKey.value = scope.slice(5)
})

onMounted(() => {
  void loadPage()
  window.addEventListener('keydown', onKeydown)
  if (storageMode.value === 'cloud' && getCloudToken()) {
    stopTodoRealtime = subscribeRealtime('todo.changed', () => {
      void reloadFromCloud().catch((reason) => {
        console.warn('待办页面云端同步失败', reason)
      })
    })
  }
})

onUnmounted(() => {
  stopTodoRealtime?.()
  stopTodoRealtime = null
  window.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <main
    ref="pageRef"
    class="todo-page"
    :class="{ 'has-detail': !!selectedTask }"
    @focusin="keepPageAnchored"
  >
    <header class="todo-mobile-titlebar">
      <div>
        <span>PLANNER</span>
        <h1>待办</h1>
      </div>
      <button type="button" class="todo-mobile-scope-button" @click="mobileScopeOpen = true">
        清单与筛选
        <svg class="todo-scope-chevron" viewBox="0 0 20 20" aria-hidden="true">
          <path d="m5.5 7.75 4.5 4.5 4.5-4.5" />
        </svg>
      </button>
    </header>

    <form class="todo-quick-capture" @submit.prevent="createTask">
      <span class="todo-capture-plus" aria-hidden="true">＋</span>
      <input
        ref="quickInput"
        v-model="quickTitle"
        class="todo-capture-title"
        maxlength="500"
        placeholder="输入任务，回车即可添加"
      />
      <select v-model="quickListKey" aria-label="添加到清单">
        <option value="none">未分类</option>
        <option v-for="list in quickListOptions" :key="list.key" :value="list.key">{{ list.title }}</option>
      </select>
      <select v-model="quickPriority" aria-label="优先级">
        <option value="none">无优先级</option>
        <option value="high">高优先级</option>
        <option value="medium">中优先级</option>
        <option value="low">低优先级</option>
      </select>
      <input v-model="quickDueLocal" type="datetime-local" aria-label="截止时间" />
      <button type="submit" class="todo-add-task-btn">添加任务</button>
    </form>

    <div class="todo-page-body">
      <aside class="todo-scope-rail" :class="{ 'is-mobile-open': mobileScopeOpen }">
        <button type="button" class="todo-scope-sheet-done" @click="mobileScopeOpen = false">完成</button>
        <section class="scope-section">
          <div class="scope-section-title">智能视图</div>
          <button type="button" class="scope-item" :class="{ active: activeScope === 'all' }" @click="setScope('all')">
            <span class="scope-glyph">◎</span><span>全部待办</span><b>{{ scopeCounts.all }}</b>
          </button>
          <button type="button" class="scope-item" :class="{ active: activeScope === 'today' }" @click="setScope('today')">
            <span class="scope-glyph">◉</span><span>今天</span><b>{{ scopeCounts.today }}</b>
          </button>
          <button type="button" class="scope-item" :class="{ active: activeScope === 'week' }" @click="setScope('week')">
            <span class="scope-glyph">▦</span><span>本周计划</span><b>{{ scopeCounts.week }}</b>
          </button>
          <button type="button" class="scope-item" :class="{ active: activeScope === 'overdue', danger: scopeCounts.overdue > 0 }" @click="setScope('overdue')">
            <span class="scope-glyph">!</span><span>已逾期</span><b>{{ scopeCounts.overdue }}</b>
          </button>
          <button type="button" class="scope-item" :class="{ active: activeScope === 'done' }" @click="setScope('done')">
            <span class="scope-glyph">✓</span><span>已完成</span><b>{{ scopeCounts.done }}</b>
          </button>
        </section>

        <section class="scope-section scope-lists">
          <div class="scope-section-title">
            <span>清单</span>
            <button type="button" title="新建清单" @click="startNewList">＋</button>
          </div>
          <form v-if="showNewList" class="scope-new-list" @submit.prevent="addList">
            <input
              v-model="newListTitle"
              data-new-list-input
              maxlength="80"
              placeholder="清单名称"
              @keydown.escape="showNewList = false"
            />
            <button type="submit">添加</button>
          </form>
          <div
            v-for="list in lists"
            :key="list.key"
            class="scope-list-row"
            :class="{ active: activeScope === scopeForKey(list.widgetId, list.id) }"
          >
            <button
              type="button"
              class="scope-item scope-list-item"
              @click="setScope(scopeForKey(list.widgetId, list.id))"
              @dblclick="startListRename(list)"
            >
              <span class="scope-list-dot" />
              <span v-if="editingListKey !== list.key">{{ list.title }}</span>
              <input
                v-else
                v-model="listTitleDraft"
                :data-list-title-input="list.key"
                class="scope-list-title-input"
                @click.stop
                @blur="saveListTitle(list)"
                @keydown.enter.prevent="saveListTitle(list)"
                @keydown.escape="editingListKey = ''"
              />
              <b>{{ allTasks.filter(task => task.widgetId === list.widgetId && task.groupId === list.id && task.status !== 'done').length }}</b>
            </button>
            <button type="button" class="scope-list-edit" title="重命名清单" @click="startListRename(list)">✎</button>
          </div>
          <div v-if="lists.length === 0" class="scope-empty">还没有清单，可先直接添加任务。</div>
          <span v-if="sourceCount > 1" class="scope-source-note">当前项目有 {{ sourceCount }} 个待办组件，任务会自动汇总。</span>
        </section>
      </aside>

      <section class="todo-board">
        <div class="todo-board-toolbar">
          <div>
            <h2>{{ currentScopeTitle }}</h2>
            <span>{{ visibleTasks.length }} 项</span>
          </div>
          <div class="todo-board-tools">
            <label class="todo-search">
              <span aria-hidden="true">⌕</span>
              <input v-model="search" placeholder="搜索任务、标签或备注" />
            </label>
            <div class="todo-status-filter" role="group" aria-label="筛选任务状态">
              <button type="button" :class="{ active: statusFilter === 'all' }" @click="statusFilter = 'all'">全部</button>
              <button type="button" :class="{ active: statusFilter === 'todo' }" @click="statusFilter = 'todo'">未开始</button>
              <button type="button" :class="{ active: statusFilter === 'doing' }" @click="statusFilter = 'doing'">进行中</button>
            </div>
            <select v-model="priorityFilter" aria-label="筛选优先级">
              <option value="all">全部优先级</option>
              <option value="high">高</option>
              <option value="medium">中</option>
              <option value="low">低</option>
              <option value="none">无</option>
            </select>
            <select v-model="tagFilter" aria-label="筛选标签">
              <option value="">全部标签</option>
              <option v-for="tag in availableTags" :key="tag" :value="tag">{{ tag }}</option>
            </select>
            <button
              v-if="search || statusFilter !== 'all' || priorityFilter !== 'all' || tagFilter"
              type="button"
              class="todo-clear-filter"
              @click="clearFilters"
            >清除</button>
            <label v-if="viewMode === 'quadrants'" class="todo-quadrant-group-picker">
              <span>分组</span>
              <select v-model="quadrantListKey" aria-label="选择四象限待办分组">
                <option value="all">全部待办</option>
                <option v-for="list in lists" :key="list.key" :value="list.key">{{ list.title }}</option>
              </select>
            </label>
            <div class="todo-view-tabs" aria-label="切换任务视图">
              <button type="button" :class="{ active: viewMode === 'list' }" @click="viewMode = 'list'">列表</button>
              <button type="button" :class="{ active: viewMode === 'timeline' }" @click="viewMode = 'timeline'">时间线</button>
              <button type="button" :class="{ active: viewMode === 'quadrants' }" @click="viewMode = 'quadrants'">四象限</button>
            </div>
          </div>
        </div>

        <div v-if="selectedCount > 0" class="todo-bulk-bar">
          <label>
            <input type="checkbox" :checked="allVisibleSelected" @change="toggleSelectAll" />
            已选 {{ selectedCount }} 项
          </label>
          <button type="button" @click="bulkComplete">批量完成</button>
          <select aria-label="批量设置优先级" @change="onBulkPriorityChange">
            <option value="">设置优先级</option>
            <option value="high">高</option>
            <option value="medium">中</option>
            <option value="low">低</option>
            <option value="none">无</option>
          </select>
          <button type="button" class="danger" @click="bulkDelete">删除</button>
          <button type="button" class="quiet" @click="selectedKeys = new Set()">取消选择</button>
        </div>

        <div v-if="loading" class="todo-board-empty">正在读取待办...</div>
        <div v-else-if="loadError" class="todo-board-empty">{{ loadError }}</div>

        <div v-else-if="viewMode === 'list'" class="todo-page-list">
          <section v-for="section in groupedTasks" :key="section.key" class="todo-task-section">
            <header>
              <div>
                <h3>{{ section.title }}</h3>
                <span v-if="section.sourceLabel">{{ section.sourceLabel }}</span>
              </div>
              <span>{{ section.tasks.length }}</span>
            </header>
            <div class="todo-task-table">
              <div
                v-for="task in section.tasks"
                :key="task.key"
                class="todo-page-task"
                :class="[task.status, `priority-${task.priority}`, { selected: selectedTaskKey === task.key }]"
                @click="openDetail(task)"
              >
                <label class="todo-select-check" @click.stop>
                  <input
                    type="checkbox"
                    :checked="selectedKeys.has(task.key)"
                    @change="toggleTaskSelection(task.key)"
                  />
                </label>
                <button
                  type="button"
                  class="todo-page-status"
                  :class="task.status"
                  :title="statusLabel(task.status)"
                  @click.stop="cycleStatus(task)"
                >
                  <span v-if="task.status === 'done'">✓</span>
                  <i v-else />
                </button>
                <div class="todo-page-task-main">
                  <input
                    v-if="editingTaskKey === task.key"
                    v-model="inlineTitleDraft"
                    :data-task-title-input="task.key"
                    class="todo-inline-title-input"
                    @click.stop
                    @blur="saveInlineEdit(task)"
                    @keydown.enter.prevent="saveInlineEdit(task)"
                    @keydown.escape="editingTaskKey = ''"
                  />
                  <button
                    v-else
                    type="button"
                    class="todo-page-task-title"
                    title="点击快速编辑标题"
                    @click.stop="startInlineEdit(task)"
                  >{{ task.text }}</button>
                  <div class="todo-page-task-meta">
                    <button
                      type="button"
                      class="page-chip page-chip-action"
                      :class="{ overdue: isOverdue(task) }"
                      title="点击快捷修改截止时间"
                      @click.stop="openQuickEditor($event, task, 'due')"
                    >{{ task.dueAt ? formatDueAt(task.dueAt) : '设置时间' }}</button>
                    <button
                      v-if="task.recurrence !== 'none'"
                      type="button"
                      class="page-chip page-chip-action"
                      title="点击快捷修改重复规则"
                      @click.stop="openQuickEditor($event, task, 'recurrence')"
                    >↻ {{ RECURRENCE_LABEL[task.recurrence] }}</button>
                    <button
                      v-for="tag in task.tags.slice(0, 3)"
                      :key="tag"
                      type="button"
                      class="page-chip page-chip-action tag"
                      title="按该标签筛选"
                      @click.stop="filterByTag(tag)"
                    >#{{ tag }}</button>
                  </div>
                  <div v-if="task.subtasks.length" class="todo-inline-subtasks">
                    <label
                      v-for="subtask in task.subtasks.slice(0, 3)"
                      :key="subtask.id"
                      class="todo-inline-subtask"
                      @click.stop
                    >
                      <input
                        type="checkbox"
                        :checked="subtask.done"
                        @change="toggleInlineSubtask(task, subtask.id)"
                      />
                      <span :class="{ done: subtask.done }">{{ subtask.text }}</span>
                    </label>
                    <span v-if="task.subtasks.length > 3" class="todo-inline-subtask-more">
                      +{{ task.subtasks.length - 3 }} 项
                    </span>
                  </div>
                </div>
                <button
                  type="button"
                  class="todo-priority-label"
                  :class="`priority-${task.priority}`"
                  title="点击快捷修改优先级"
                  @click.stop="openQuickEditor($event, task, 'priority')"
                >{{ PRIORITY_LABEL[task.priority] }}</button>
                <button
                  type="button"
                  class="todo-page-due"
                  title="点击快捷修改截止时间"
                  @click.stop="openQuickEditor($event, task, 'due')"
                >{{ task.dueAt ? formatDueAt(task.dueAt) : '未排期' }}</button>
              </div>
            </div>
          </section>
          <div v-if="visibleTasks.length === 0" class="todo-board-empty">
            <span class="todo-empty-mark">○</span>
            <strong>这里还没有任务</strong>
            <span>在上方输入任务名称，或切换一个清单查看。</span>
          </div>
        </div>

        <div v-else-if="viewMode === 'timeline'" class="todo-wide-timeline">
          <div class="todo-timeline-columns">
            <section
              v-for="column in timelineColumns"
              :key="column.key"
              class="todo-timeline-column"
              :class="`timeline-${column.key}`"
            >
              <header>
                <strong>{{ column.label }}</strong>
                <span>{{ column.sublabel }}</span>
                <b>{{ column.tasks.length }}</b>
              </header>
              <div class="todo-timeline-cards">
                <button
                  v-for="task in column.tasks"
                  :key="task.key"
                  type="button"
                  class="todo-timeline-card"
                  :class="[task.status, `priority-${task.priority}`]"
                  @click="openDetail(task)"
                >
                  <span>{{ task.text }}</span>
                  <small>{{ listNameForTask(task) }}</small>
                  <i>{{ PRIORITY_LABEL[task.priority] }}</i>
                </button>
              </div>
            </section>
          </div>
        </div>

        <div v-else class="todo-large-quadrants">
          <section
            v-for="quadrant in quadrants"
            :key="quadrant.key"
            class="todo-large-quadrant"
            :class="[
              `quadrant-${quadrant.key}`,
              {
                'is-drop-target': quadrantDragOver === quadrant.key,
              },
            ]"
            :data-quadrant-key="quadrant.key"
            @dragenter.prevent="setQuadrantDragOver($event, quadrant.key)"
            @dragover.prevent="setQuadrantDragOver($event, quadrant.key)"
            @dragleave="clearQuadrantDragOver($event, quadrant.key)"
            @drop="dropTaskOnQuadrant($event, quadrant.key)"
          >
            <header>
              <div>
                <h3>{{ quadrant.title }}</h3>
                <span>{{ quadrant.hint }}</span>
              </div>
              <div class="todo-quadrant-header-actions">
                <b>{{ quadrant.tasks.length }}</b>
                <button
                  type="button"
                  class="todo-quadrant-add-trigger"
                  :aria-label="`在${quadrant.title}添加任务`"
                  :title="`在${quadrant.title}添加任务`"
                  @click="beginQuadrantAdd(quadrant.key)"
                >＋</button>
              </div>
            </header>
            <div class="todo-quadrant-task-list">
              <div
                v-for="task in quadrant.tasks"
                :key="task.key"
                class="todo-quadrant-card"
                :class="[
                  task.status,
                  `priority-${task.priority}`,
                  { 'is-dragging': quadrantDraggingKey === task.key },
                ]"
                draggable="true"
                title="拖动到其他象限即可重新分类"
                @dragstart="startQuadrantDrag($event, task)"
                @dragend="endQuadrantDrag"
              >
                <button
                  type="button"
                  class="todo-quadrant-card-status"
                  :class="task.status"
                  :aria-label="task.status === 'done' ? '恢复为待办' : '标记为已完成'"
                  :title="task.status === 'done' ? '恢复为待办' : '标记为已完成'"
                  @click.stop="toggleTaskDone(task)"
                >
                  <span v-if="task.status === 'done'">✓</span>
                  <i v-else-if="task.status === 'doing'" />
                </button>
                <button
                  type="button"
                  class="todo-quadrant-card-body"
                  @click="openDetail(task)"
                >
                  <strong>{{ task.text }}</strong>
                  <small>{{ task.dueAt ? formatDueAt(task.dueAt) : listNameForTask(task) }}</small>
                </button>
              </div>
              <span v-if="quadrant.tasks.length === 0" class="todo-large-quadrant-empty">暂时没有任务</span>
            </div>
            <form
              v-if="openQuadrantAdd === quadrant.key"
              class="todo-quadrant-add-form"
              @submit.prevent="createQuadrantTask(quadrant.key)"
            >
              <input
                v-model="quadrantDrafts[quadrant.key]"
                :data-quadrant-add-input="quadrant.key"
                maxlength="500"
                :placeholder="`添加到${quadrant.title}，回车保存`"
                @keydown.esc.prevent="cancelQuadrantAdd(quadrant.key)"
              />
              <button type="submit">添加</button>
              <button
                type="button"
                class="quiet"
                aria-label="取消添加"
                @click="cancelQuadrantAdd(quadrant.key)"
              >✕</button>
            </form>
            <button
              v-else
              type="button"
              class="todo-quadrant-add-row"
              @click="beginQuadrantAdd(quadrant.key)"
            >＋ 添加任务</button>
          </section>
        </div>
      </section>

      <aside class="todo-detail-pane" :class="{ 'is-open': !!selectedTask }">
        <form v-if="detailDraft && selectedTask" class="todo-detail-form" @submit.prevent="saveDetail">
          <header>
            <div>
              <span>任务详情</span>
              <small>{{ listNameForTask(selectedTask) }}</small>
            </div>
            <button type="button" title="关闭详情" @click="closeDetail">✕</button>
          </header>
          <div class="todo-detail-scroll">
            <label class="todo-page-field wide">
              <span>标题</span>
              <input v-model="detailDraft.text" required maxlength="500" />
            </label>
            <div class="todo-page-field-grid">
              <label class="todo-page-field">
                <span>优先级</span>
                <select v-model="detailDraft.priority">
                  <option value="none">无</option>
                  <option value="high">高</option>
                  <option value="medium">中</option>
                  <option value="low">低</option>
                </select>
              </label>
              <label class="todo-page-field">
                <span>四象限</span>
                <select v-model="detailDraft.quadrant">
                  <option value="do">重要且紧急</option>
                  <option value="plan">重要不紧急</option>
                  <option value="delegate">紧急不重要</option>
                  <option value="later">不重要不紧急</option>
                </select>
              </label>
              <label class="todo-page-field">
                <span>清单</span>
                <select v-model="detailDraft.groupId">
                  <option value="none">未分类</option>
                  <option v-for="list in detailLists" :key="list.id" :value="list.id">{{ list.title }}</option>
                </select>
              </label>
            </div>
            <div class="todo-page-field wide">
              <span>截止时间</span>
              <input v-model="detailDraft.dueAtLocal" type="datetime-local" />
              <div class="todo-due-presets" aria-label="智能设置截止时间">
                <button
                  v-for="preset in smartDuePresets"
                  :key="preset.key"
                  type="button"
                  :class="{ active: detailDraft.dueAtLocal === preset.value }"
                  @click="setDraftDue(preset.value)"
                >{{ preset.label }}</button>
                <button
                  v-if="detailDraft.dueAtLocal"
                  type="button"
                  class="clear"
                  @click="setDraftDue('')"
                >清除时间</button>
              </div>
            </div>
            <label class="todo-important-toggle">
              <input v-model="detailDraft.important" type="checkbox" />
              <span>标记为重要任务</span>
            </label>
            <div class="todo-page-field wide">
              <span>重复规则</span>
              <div class="todo-page-recurrence">
                <button
                  v-for="option in RECURRENCE_OPTIONS"
                  :key="option.value"
                  type="button"
                  :class="{ active: detailDraft.recurrence === option.value }"
                  @click="detailDraft.recurrence = option.value"
                >{{ option.label }}</button>
              </div>
            </div>
            <div
              ref="tagFieldRef"
              class="todo-page-field wide tag-field"
              @focusin="tagAssistOpen = true"
              @focusout="onTagFieldFocusOut"
              @mouseenter="tagAssistOpen = true"
              @mouseleave="tagAssistOpen = false"
            >
              <span>标签</span>
              <input v-model="detailDraft.tagsText" placeholder="输入自定义标签，用逗号分隔" />
              <div v-if="draftTags.length" class="todo-selected-tags">
                <button
                  v-for="tag in draftTags"
                  :key="tag"
                  type="button"
                  class="selected"
                  @click="removeDraftTag(tag)"
                >#{{ tag }} <span>×</span></button>
              </div>
              <div v-if="tagAssistOpen && (smartTagSuggestions.length || commonTagSuggestions.length)" class="todo-tag-assist">
                <div v-if="smartTagSuggestions.length">
                  <span class="todo-tag-assist-label">智能推荐</span>
                  <div class="todo-tag-options">
                    <button
                      v-for="tag in smartTagSuggestions"
                      :key="`smart-${tag}`"
                      type="button"
                      class="smart"
                      @click="addDraftTag(tag)"
                    >+ {{ tag }}</button>
                  </div>
                </div>
                <div>
                  <span class="todo-tag-assist-label">程序员常用</span>
                  <div class="todo-tag-options">
                    <button
                      v-for="tag in commonTagSuggestions"
                      :key="`common-${tag}`"
                      type="button"
                      @click="addDraftTag(tag)"
                    >+ {{ tag }}</button>
                  </div>
                </div>
              </div>
            </div>
            <div class="todo-page-subtasks">
              <div class="todo-page-subtasks-head">
                <span>子任务 / 检查事项</span>
                <small>{{ detailSubtaskLabel }}</small>
              </div>
              <label v-for="subtask in detailDraft.subtasks" :key="subtask.id" class="todo-page-subtask">
                <input v-model="subtask.done" type="checkbox" />
                <input v-model="subtask.text" maxlength="300" />
                <button type="button" @click="removeSubtask(subtask.id)">✕</button>
              </label>
              <div class="todo-page-subtask-add">
                <input v-model="newSubtask" placeholder="添加检查事项" @keydown.enter.prevent="addSubtask" />
                <button type="button" @click="addSubtask">添加</button>
              </div>
            </div>
            <label class="todo-page-field wide">
              <span>备注</span>
              <textarea v-model="detailDraft.notes" rows="5" maxlength="5000" />
            </label>
          </div>
          <footer>
            <button
              v-if="selectedTask"
              type="button"
              class="delete"
              @click="deleteTask(selectedTask)"
            >删除任务</button>
            <span />
            <button type="submit" class="primary">保存修改</button>
          </footer>
        </form>

        <div v-else class="todo-detail-empty">
          <span class="todo-detail-empty-icon">⌁</span>
          <strong>选中任务查看详情</strong>
          <p>右侧常驻详情面板让你连续挑选、修改和切换任务，不必反复打开弹窗。</p>
          <div class="todo-detail-tips">
            <span><kbd>N</kbd> 新建任务</span>
            <span><kbd>Esc</kbd> 清除选择</span>
            <span>双击任务标题可快速改名</span>
          </div>
          <div class="todo-focus-block">
            <div>
              <strong>建议先处理</strong>
              <span>{{ focusTasks.length }} 项</span>
            </div>
            <button
              v-for="task in focusTasks"
              :key="task.key"
              type="button"
              @click="openDetail(task)"
            >
              <span :class="{ overdue: isOverdue(task) }">{{ task.text }}</span>
              <small>{{ task.dueAt ? formatDueAt(task.dueAt) : '未排期' }}</small>
            </button>
            <p v-if="focusTasks.length === 0">当前没有逾期或重要任务。</p>
          </div>
        </div>
      </aside>
    </div>

    <button
      v-if="mobileScopeOpen"
      type="button"
      class="todo-mobile-backdrop scope-backdrop"
      aria-label="关闭清单选择"
      @click="mobileScopeOpen = false"
    />
    <button
      v-if="selectedTask"
      type="button"
      class="todo-mobile-backdrop detail-backdrop"
      aria-label="关闭任务详情"
      @click="closeDetail"
    />

    <Teleport to="body">
      <template v-if="quickEditor && quickEditorTask">
        <button
          type="button"
          class="todo-quick-editor-backdrop"
          aria-label="关闭快捷编辑"
          @pointerdown="closeQuickEditor"
        />
        <div
          class="todo-quick-editor"
          role="menu"
          :aria-label="quickEditorTitle"
          :style="{ left: quickEditor.x + 'px', top: quickEditor.y + 'px' }"
        >
          <div class="todo-quick-editor-head">
            <strong>{{ quickEditorTitle }}</strong>
            <small>{{ quickEditorTask.text }}</small>
          </div>
          <button
            v-for="option in quickEditorOptions"
            :key="`${quickEditor.kind}-${option.value}`"
            type="button"
            role="menuitemradio"
            :aria-checked="option.active"
            :class="{ active: option.active }"
            @click="applyQuickEditor(option.value)"
          >
            <span>{{ option.label }}</span>
            <i v-if="option.active">✓</i>
          </button>
        </div>
      </template>
    </Teleport>
  </main>
</template>

<style scoped>
.todo-page {
  min-width: 0;
  flex: 1;
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--color-bg);
  color: var(--color-ink);
}
.todo-page-header {
  flex-shrink: 0;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
  padding: 22px 26px 14px;
}
.todo-heading { min-width: 0; }
.todo-eyebrow {
  display: flex;
  align-items: center;
  gap: 9px;
  margin-bottom: 7px;
  color: var(--color-primary-hover);
  font-size: 0.58rem;
  font-weight: 780;
  letter-spacing: 0.09em;
}
.todo-sync-mark {
  padding: 2px 7px;
  border-radius: 999px;
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
  font-size: 0.52rem;
  letter-spacing: 0;
}
.todo-title-line {
  display: flex;
  align-items: center;
  gap: 13px;
  min-width: 0;
}
.todo-title-line h1 {
  min-width: 0;
  overflow: hidden;
  font-size: clamp(1.28rem, 2vw, 1.72rem);
  font-weight: 790;
  letter-spacing: -0.045em;
  line-height: 1.16;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-title-mobile { display: none; }
.todo-heading > p {
  margin-top: 7px;
  color: var(--color-ink-3);
  font-size: 0.68rem;
  line-height: 1.5;
}
.todo-project-select {
  height: 27px;
  max-width: 150px;
  padding: 0 7px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink-2);
  font: 600 0.63rem var(--font-family);
}
.todo-project-select:focus { border-color: var(--color-primary); box-shadow: var(--focus-ring); }
.todo-header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}
.todo-shortcut {
  color: var(--color-ink-3);
  font-size: 0.58rem;
}
kbd {
  min-width: 18px;
  display: inline-grid;
  place-items: center;
  height: 18px;
  padding: 0 4px;
  border: 1px solid var(--color-border);
  border-bottom-width: 2px;
  border-radius: 4px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  font: 650 0.54rem var(--font-mono);
}
.todo-back-btn {
  height: 30px;
  padding: 0 11px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 650 0.64rem var(--font-family);
}
.todo-back-btn:hover { border-color: var(--color-primary); color: var(--color-primary-hover); }

.todo-overview {
  flex-shrink: 0;
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 9px;
  padding: 0 26px 12px;
}
.todo-overview button {
  min-width: 0;
  display: grid;
  grid-template-columns: 1fr auto;
  align-items: end;
  gap: 2px 12px;
  padding: 10px 12px;
  border: 1px solid var(--color-border);
  border-radius: 10px;
  background: color-mix(in srgb, var(--color-surface) 86%, transparent);
  color: var(--color-ink-2);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: border-color 150ms ease, background 150ms ease, transform 150ms ease;
}
.todo-overview button:hover { transform: translateY(-1px); border-color: color-mix(in srgb, var(--color-primary) 34%, var(--color-border)); }
.todo-overview button.active { border-color: color-mix(in srgb, var(--color-primary) 54%, var(--color-border)); background: var(--color-primary-soft); }
.todo-overview button span { font-size: 0.61rem; font-weight: 650; }
.todo-overview button strong { grid-row: span 2; color: var(--color-ink); font-size: 1.34rem; font-variant-numeric: tabular-nums; line-height: 1; }
.todo-overview button small { color: var(--color-ink-3); font-size: 0.54rem; }
.todo-overview button.urgent strong { color: #b7791f; }
.todo-overview button.danger strong { color: var(--color-danger); }

.todo-quick-capture {
  flex-shrink: 0;
  display: grid;
  grid-template-columns: 26px minmax(180px, 1fr) 130px 120px 170px auto;
  align-items: center;
  gap: 7px;
  margin: 0 26px 12px;
  padding: 7px;
  border: 1px solid var(--color-border);
  border-radius: 11px;
  background: var(--color-surface);
  box-shadow: 0 4px 18px rgba(15, 23, 42, 0.045);
}
.todo-capture-plus {
  width: 24px;
  height: 24px;
  display: grid;
  place-items: center;
  border-radius: 7px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-size: 1rem;
}
.todo-quick-capture input,
.todo-quick-capture select,
.todo-board-tools input,
.todo-board-tools select,
.todo-page-field input,
.todo-page-field select,
.todo-page-field textarea,
.todo-page-subtask input,
.todo-page-subtask-add input {
  min-width: 0;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink);
  font-family: inherit;
}
.todo-quick-capture input,
.todo-quick-capture select {
  height: 30px;
  padding: 0 8px;
  font-size: 0.66rem;
}
.todo-capture-title { font-size: 0.74rem !important; }
.todo-quick-capture input:focus,
.todo-quick-capture select:focus,
.todo-board-tools input:focus,
.todo-board-tools select:focus,
.todo-page-field input:focus,
.todo-page-field select:focus,
.todo-page-field textarea:focus {
  border-color: var(--color-primary);
  box-shadow: var(--focus-ring);
}
.todo-add-task-btn {
  height: 30px;
  padding: 0 13px;
  border: 0;
  border-radius: 7px;
  background: var(--color-primary);
  color: #0d352d;
  cursor: pointer;
  font: 730 0.66rem var(--font-family);
}
.todo-add-task-btn:hover { background: var(--color-primary-hover); color: #fff; }

.todo-page-body {
  position: relative;
  min-height: 0;
  flex: 1;
  display: grid;
  grid-template-columns: 205px minmax(380px, 1fr) 330px;
  gap: 10px;
  padding: 0 14px 14px;
}
.todo-scope-rail,
.todo-board,
.todo-detail-pane {
  min-height: 0;
  border: 1px solid var(--color-border);
  border-radius: 12px;
  background: color-mix(in srgb, var(--color-surface) 92%, transparent);
}
.todo-scope-rail {
  overflow-y: auto;
  padding: 11px 9px;
}
.scope-section + .scope-section { margin-top: 15px; padding-top: 13px; border-top: 1px solid var(--color-line); }
.scope-section-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 0 5px 7px;
  color: var(--color-ink-3);
  font-size: 0.55rem;
  font-weight: 760;
  letter-spacing: 0.07em;
}
.scope-section-title button {
  width: 20px;
  height: 20px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font: 700 0.8rem var(--font-family);
}
.scope-section-title button:hover { background: var(--color-primary-soft); color: var(--color-primary); }
.scope-item {
  width: 100%;
  min-height: 31px;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 5px 7px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--color-ink-2);
  cursor: pointer;
  font: 600 0.66rem var(--font-family);
  text-align: left;
}
.scope-item:hover { background: color-mix(in srgb, var(--color-ink) 4%, transparent); }
.scope-item.active { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.scope-item b {
  margin-left: auto;
  color: var(--color-ink-3);
  font-size: 0.57rem;
  font-variant-numeric: tabular-nums;
}
.scope-item.active b { color: var(--color-primary-hover); }
.scope-item.danger b { color: var(--color-danger); }
.scope-glyph {
  width: 18px;
  height: 18px;
  display: grid;
  place-items: center;
  flex: 0 0 18px;
  color: var(--color-primary);
  font: 760 0.65rem var(--font-mono);
}
.scope-item.danger .scope-glyph { color: var(--color-danger); }
.scope-list-row { display: flex; align-items: center; }
.scope-list-row.active .scope-item {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.scope-list-item { min-width: 0; flex: 1; }
.scope-list-item > span:nth-child(2) {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.scope-list-dot {
  width: 7px;
  height: 7px;
  flex: 0 0 7px;
  border-radius: 50%;
  background: color-mix(in srgb, var(--color-primary) 55%, var(--color-border));
}
.scope-list-edit {
  width: 23px;
  height: 23px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  opacity: 0;
  font-size: 0.58rem;
}
.scope-list-row:hover .scope-list-edit { opacity: 1; }
.scope-list-title-input {
  min-width: 0;
  flex: 1;
  height: 22px;
  padding: 0 4px;
  border: 1px solid var(--color-primary);
  border-radius: 5px;
  outline: none;
  background: var(--color-surface);
  font: 600 0.63rem var(--font-family);
}
.scope-new-list {
  display: flex;
  gap: 4px;
  padding: 3px;
}
.scope-new-list input {
  min-width: 0;
  flex: 1;
  height: 27px;
  padding: 0 6px;
  border: 1px solid var(--color-primary);
  border-radius: 6px;
  outline: none;
  font: 0.63rem var(--font-family);
}
.scope-new-list button {
  border: 0;
  border-radius: 6px;
  background: var(--color-primary);
  color: #fff;
  cursor: pointer;
  font: 650 0.59rem var(--font-family);
}
.scope-empty,
.scope-source-note {
  display: block;
  padding: 6px 7px;
  color: var(--color-ink-3);
  font-size: 0.55rem;
  line-height: 1.5;
}

.todo-board {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.todo-board-toolbar {
  flex-shrink: 0;
  min-height: 48px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 11px;
  border-bottom: 1px solid var(--color-line);
}
.todo-board-toolbar > div:first-child {
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 7px;
}
.todo-board-toolbar h2 {
  overflow: hidden;
  font-size: 0.86rem;
  font-weight: 760;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-board-toolbar > div:first-child span { color: var(--color-ink-3); font-size: 0.56rem; }
.todo-board-tools {
  min-width: 0;
  flex: 1 1 100%;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 6px;
}
.todo-search {
  position: relative;
  min-width: 130px;
  flex: 1 1 150px;
  display: flex;
  align-items: center;
}
.todo-search > span {
  position: absolute;
  left: 8px;
  color: var(--color-ink-3);
  font-size: 0.8rem;
}
.todo-search input {
  width: 100%;
  height: 28px;
  padding: 0 7px 0 24px;
  font-size: 0.61rem;
}
.todo-board-tools > select {
  max-width: 104px;
  height: 28px;
  padding: 0 5px;
  font-size: 0.59rem;
}
.todo-clear-filter {
  height: 28px;
  padding: 0 7px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font: 600 0.57rem var(--font-family);
}
.todo-clear-filter:hover { color: var(--color-danger); }
.todo-view-tabs {
  display: inline-flex;
  padding: 2px;
  border-radius: 7px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
}
.todo-view-tabs button {
  height: 24px;
  padding: 0 8px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font: 650 0.58rem var(--font-family);
}
.todo-view-tabs button.active { background: var(--color-surface); color: var(--color-primary-hover); box-shadow: 0 1px 3px rgba(0,0,0,0.1); }
.todo-bulk-bar {
  flex-shrink: 0;
  min-height: 38px;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-bottom: 1px solid var(--color-line);
  background: color-mix(in srgb, var(--color-primary) 6%, var(--color-surface));
}
.todo-bulk-bar label { display: flex; align-items: center; gap: 5px; color: var(--color-ink-2); font-size: 0.61rem; }
.todo-bulk-bar button,
.todo-bulk-bar select {
  height: 27px;
  padding: 0 8px;
  border: 1px solid var(--color-border);
  border-radius: 6px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 600 0.58rem var(--font-family);
}
.todo-bulk-bar button.danger { color: var(--color-danger); }
.todo-bulk-bar button.quiet { margin-left: auto; border: 0; background: transparent; color: var(--color-ink-3); }
.todo-page-list { min-height: 0; flex: 1; overflow-y: auto; padding: 10px; }
.todo-task-section + .todo-task-section { margin-top: 12px; }
.todo-task-section > header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 3px 7px 6px;
}
.todo-task-section > header > div { display: flex; align-items: baseline; gap: 7px; }
.todo-task-section h3 { font-size: 0.67rem; font-weight: 730; }
.todo-task-section header span { color: var(--color-ink-3); font-size: 0.54rem; }
.todo-task-table {
  overflow: hidden;
  border: 1px solid color-mix(in srgb, var(--color-border) 84%, transparent);
  border-radius: 9px;
  background: var(--color-surface);
}
.todo-page-task {
  min-height: 42px;
  display: grid;
  grid-template-columns: 20px 22px minmax(0, 1fr) auto 94px;
  align-items: center;
  gap: 7px;
  padding: 6px 9px;
  border-left: 2px solid transparent;
  cursor: pointer;
  transition: background 140ms ease;
}
.todo-page-task + .todo-page-task { border-top: 1px solid color-mix(in srgb, var(--color-line) 75%, transparent); }
.todo-page-task:hover { background: color-mix(in srgb, var(--color-primary) 4%, transparent); }
.todo-page-task.selected { background: var(--color-primary-soft); }
.todo-page-task.priority-high { border-left-color: color-mix(in srgb, var(--color-danger) 64%, transparent); }
.todo-page-task.priority-medium { border-left-color: color-mix(in srgb, #f59e0b 62%, transparent); }
.todo-page-task.priority-low { border-left-color: color-mix(in srgb, var(--status-drink) 50%, transparent); }
.todo-select-check input,
.todo-bulk-bar input,
.todo-important-toggle input,
.todo-page-subtask input[type="checkbox"] { accent-color: var(--color-primary); }
.todo-page-status {
  width: 21px;
  height: 21px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 1.6px solid var(--color-ink-3);
  border-radius: 50%;
  background: transparent;
  color: #fff;
  cursor: pointer;
  font: 760 0.58rem var(--font-family);
}
.todo-page-status.doing { border-color: var(--status-idle); background: color-mix(in srgb, var(--status-idle) 16%, transparent); }
.todo-page-status.doing i { width: 6px; height: 6px; border-radius: 50%; background: var(--status-idle); }
.todo-page-status.done { border-color: var(--color-primary); background: var(--color-primary); }
.todo-page-task-main { min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.todo-page-task-title {
  width: fit-content;
  max-width: 100%;
  align-self: flex-start;
  min-width: 0;
  overflow: hidden;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-ink);
  cursor: text;
  font: 620 0.69rem/1.35 var(--font-family);
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-page-task.done .todo-page-task-title { color: var(--color-ink-3); text-decoration: line-through; }
.todo-page-task-meta { display: flex; align-items: center; gap: 3px; overflow: hidden; }
.todo-inline-subtasks {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-top: 3px;
  padding-left: 1px;
}
.todo-inline-subtask {
  min-height: 22px;
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--color-ink-2);
  cursor: pointer;
  font-size: 0.7rem;
  line-height: 1.35;
}
.todo-inline-subtask input {
  width: 14px;
  height: 14px;
  flex: 0 0 14px;
  margin: 0;
  accent-color: var(--color-primary);
}
.todo-inline-subtask span {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-inline-subtask span.done {
  color: var(--color-ink-3);
  text-decoration: line-through;
}
.todo-inline-subtask-more {
  align-self: flex-start;
  padding-left: 20px;
  color: var(--color-ink-3);
  font-size: 0.65rem;
}
.page-chip {
  min-width: 0;
  max-width: 112px;
  overflow: hidden;
  padding: 1px 5px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
  color: var(--color-ink-3);
  font-size: 0.5rem;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.page-chip.overdue { background: color-mix(in srgb, var(--color-danger) 9%, transparent); color: var(--color-danger); }
.page-chip.tag { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.page-chip-action {
  border: 0;
  cursor: pointer;
  font-family: inherit;
  transition: background 120ms ease, transform 100ms ease;
}
.page-chip-action:hover { background: var(--ios-fill-strong, var(--color-surface-soft)); }
.page-chip-action:active { transform: scale(0.97); }
.todo-priority-label {
  padding: 2px 6px;
  border: 0;
  border-radius: 999px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
  color: var(--color-ink-3);
  cursor: pointer;
  font-family: inherit;
  font-size: 0.5rem;
  font-weight: 650;
}
.todo-priority-label.priority-high { background: color-mix(in srgb, var(--color-danger) 9%, transparent); color: var(--color-danger); }
.todo-priority-label.priority-medium { background: color-mix(in srgb, #f59e0b 12%, transparent); color: #a36b13; }
.todo-priority-label.priority-low { background: color-mix(in srgb, var(--status-drink) 10%, transparent); color: var(--status-drink-dark); }
.todo-page-due {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font-family: inherit;
  font-size: 0.52rem;
  text-align: right;
}
.todo-inline-title-input {
  width: 100%;
  height: 25px;
  padding: 0 5px;
  border: 1px solid var(--color-primary);
  border-radius: 5px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink);
  font: 620 0.69rem var(--font-family);
}
.todo-board-empty {
  min-height: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 30px;
  color: var(--color-ink-3);
  text-align: center;
}
.todo-board-empty strong { color: var(--color-ink-2); font-size: 0.74rem; }
.todo-board-empty span { font-size: 0.62rem; }
.todo-empty-mark { color: var(--color-primary); font-size: 1.8rem !important; }

.todo-wide-timeline { min-height: 0; flex: 1; overflow: auto; padding: 10px; }
.todo-timeline-columns {
  min-width: max-content;
  height: 100%;
  display: grid;
  grid-auto-flow: column;
  grid-auto-columns: minmax(180px, 1fr);
  gap: 8px;
}
.todo-timeline-column {
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--color-border);
  border-radius: 9px;
  background: color-mix(in srgb, var(--color-surface-soft) 42%, transparent);
  overflow: hidden;
}
.todo-timeline-column > header {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 1px 7px;
  padding: 7px 8px;
  border-bottom: 1px solid var(--color-line);
}
.todo-timeline-column header strong { font-size: 0.62rem; }
.todo-timeline-column header span { color: var(--color-ink-3); font-size: 0.5rem; }
.todo-timeline-column header b { grid-row: span 2; color: var(--color-ink-3); font-size: 0.58rem; }
.timeline-overdue { border-color: color-mix(in srgb, var(--color-danger) 28%, var(--color-border)); }
.todo-timeline-cards { min-height: 0; flex: 1; overflow-y: auto; display: flex; flex-direction: column; gap: 5px; padding: 6px; }
.todo-timeline-card {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 7px;
  border: 1px solid color-mix(in srgb, var(--color-border) 82%, transparent);
  border-left: 2px solid color-mix(in srgb, var(--color-primary) 35%, var(--color-border));
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-ink);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
}
.todo-timeline-card:hover { border-color: var(--color-primary); }
.todo-timeline-card.priority-high { border-left-color: var(--color-danger); }
.todo-timeline-card.priority-medium { border-left-color: #f59e0b; }
.todo-timeline-card > span { font-size: 0.62rem; font-weight: 620; line-height: 1.35; }
.todo-timeline-card small { color: var(--color-ink-3); font-size: 0.49rem; }
.todo-timeline-card i { align-self: flex-start; margin-top: 2px; color: var(--color-ink-3); font-size: 0.46rem; font-style: normal; }
.todo-timeline-card.done > span { color: var(--color-ink-3); text-decoration: line-through; }

.todo-large-quadrants {
  min-height: 0;
  flex: 1;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  grid-template-rows: repeat(2, minmax(0, 1fr));
  gap: 9px;
  padding: 10px;
}
.todo-large-quadrant {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding: 9px;
  border: 1px solid var(--color-border);
  border-radius: 9px;
  background: color-mix(in srgb, var(--color-surface) 76%, transparent);
  overflow: hidden;
}
.todo-large-quadrant > header {
  flex-shrink: 0;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 7px;
}
.todo-large-quadrant h3 { font-size: 0.69rem; font-weight: 760; }
.todo-large-quadrant header span { color: var(--color-ink-3); font-size: 0.52rem; }
.todo-large-quadrant header b { color: var(--color-ink-3); font-size: 0.62rem; }
.todo-quadrant-header-actions {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.todo-quadrant-add-trigger {
  width: 22px;
  height: 22px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: var(--ios-fill);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 650 0.9rem/1 var(--font-family);
}
.todo-quadrant-add-trigger:hover {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.todo-quadrant-task-list { min-height: 0; flex: 1; overflow-y: auto; display: flex; flex-direction: column; gap: 5px; }
.quadrant-do { border-color: color-mix(in srgb, var(--color-danger) 26%, var(--color-border)); }
.quadrant-plan { border-color: color-mix(in srgb, #f59e0b 28%, var(--color-border)); }
.quadrant-delegate { border-color: color-mix(in srgb, var(--status-drink) 28%, var(--color-border)); }
.todo-quadrant-card {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  padding: 7px;
  border: 1px solid color-mix(in srgb, var(--color-border) 78%, transparent);
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-ink);
  cursor: grab;
  font-family: inherit;
  text-align: left;
}
.todo-quadrant-card:active { cursor: grabbing; }
.todo-quadrant-card:hover { border-color: var(--color-primary); }
.todo-quadrant-card-status {
  width: 18px;
  height: 18px;
  margin-top: 1px;
  flex: 0 0 18px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 1.5px solid var(--color-ink-3);
  border-radius: 50%;
  background: transparent;
  color: #fff;
  cursor: pointer;
  font: 700 0.62rem/1 var(--font-family);
}
.todo-quadrant-card-status.doing { border-color: var(--status-idle); background: var(--status-idle); }
.todo-quadrant-card-status.done { border-color: var(--color-primary); background: var(--color-primary); }
.todo-quadrant-card-status i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: #fff;
}
.todo-quadrant-card-body {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-family: inherit;
  text-align: left;
}
.todo-quadrant-card strong { font-size: 0.61rem; font-weight: 620; line-height: 1.35; }
.todo-quadrant-card small { color: var(--color-ink-3); font-size: 0.49rem; }
.todo-quadrant-card.done strong { color: var(--color-ink-3); text-decoration: line-through; }
.todo-large-quadrant-empty { padding: 18px; color: var(--color-ink-3); font-size: 0.58rem; text-align: center; }
.todo-quadrant-add-row {
  min-height: 27px;
  flex: 0 0 auto;
  margin-top: 6px;
  padding: 0 8px;
  border: 1px dashed var(--color-border);
  border-radius: 8px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font: 560 0.58rem var(--font-family);
  text-align: left;
}
.todo-quadrant-add-row:hover {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.todo-quadrant-add-form {
  flex: 0 0 auto;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  gap: 5px;
  margin-top: 6px;
}
.todo-quadrant-add-form input {
  min-width: 0;
  height: 30px;
  padding: 0 8px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink);
  font: 0.68rem var(--font-family);
}
.todo-quadrant-add-form input:focus {
  border-color: var(--color-primary);
  box-shadow: var(--focus-ring);
}
.todo-quadrant-add-form button {
  height: 30px;
  padding: 0 9px;
  border: 0;
  border-radius: 8px;
  background: var(--color-primary);
  color: #07372e;
  cursor: pointer;
  font: 650 0.62rem var(--font-family);
}
.todo-quadrant-add-form button.quiet {
  width: 30px;
  padding: 0;
  background: var(--ios-fill);
  color: var(--color-ink-3);
}

.todo-detail-pane {
  overflow: hidden;
}
.todo-detail-form {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.todo-detail-form > header {
  min-height: 45px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 11px;
  border-bottom: 1px solid var(--color-line);
}
.todo-detail-form > header > div { display: flex; flex-direction: column; gap: 2px; }
.todo-detail-form > header span { font-size: 0.68rem; font-weight: 730; }
.todo-detail-form > header small { color: var(--color-ink-3); font-size: 0.52rem; }
.todo-detail-form > header button {
  width: 25px;
  height: 25px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
}
.todo-detail-form > header button:hover { background: color-mix(in srgb, var(--color-ink) 5%, transparent); color: var(--color-ink); }
.todo-detail-scroll {
  min-height: 0;
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 11px;
}
.todo-page-field { min-width: 0; display: flex; flex-direction: column; gap: 4px; color: var(--color-ink-2); font-size: 0.58rem; }
.todo-page-field > span { font-weight: 650; }
.todo-page-field input,
.todo-page-field select { width: 100%; height: 30px; padding: 0 7px; font-size: 0.64rem; }
.todo-page-field textarea { width: 100%; min-height: 82px; padding: 7px; resize: vertical; font-size: 0.64rem; line-height: 1.45; }
.todo-page-field-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
.todo-important-toggle { display: flex; align-items: center; gap: 6px; color: var(--color-ink-2); cursor: pointer; font-size: 0.61rem; }
.todo-page-recurrence { display: flex; flex-wrap: wrap; gap: 4px; }
.todo-page-recurrence button {
  padding: 4px 7px;
  border: 1px solid var(--color-border);
  border-radius: 999px;
  background: var(--color-surface);
  color: var(--color-ink-3);
  cursor: pointer;
  font: 600 0.54rem var(--font-family);
}
.todo-page-recurrence button.active { border-color: var(--color-primary); background: var(--color-primary-soft); color: var(--color-primary-hover); }
.todo-page-subtasks {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 8px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
}
.todo-page-subtasks legend { padding: 0 4px; color: var(--color-ink-2); font-size: 0.58rem; font-weight: 650; }
.todo-page-subtasks legend span { color: var(--color-primary-hover); font-size: 0.51rem; }
.todo-page-subtask,
.todo-page-subtask-add { display: flex; align-items: center; gap: 5px; }
.todo-page-subtask input:not([type="checkbox"]),
.todo-page-subtask-add input {
  min-width: 0;
  flex: 1;
  height: 27px;
  padding: 0 6px;
  font-size: 0.61rem;
}
.todo-page-subtask button,
.todo-page-subtask-add button {
  height: 27px;
  padding: 0 7px;
  border: 0;
  border-radius: 5px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
  color: var(--color-ink-3);
  cursor: pointer;
  font: 600 0.55rem var(--font-family);
}
.todo-page-subtask-add button { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.todo-detail-form > footer {
  flex-shrink: 0;
  display: grid;
  grid-template-columns: auto 1fr auto;
  gap: 8px;
  padding: 8px 11px;
  border-top: 1px solid var(--color-line);
}
.todo-detail-form > footer button {
  height: 29px;
  padding: 0 10px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 650 0.61rem var(--font-family);
}
.todo-detail-form > footer button.delete { border-color: transparent; background: transparent; color: var(--color-danger); }
.todo-detail-form > footer button.primary { border-color: var(--color-primary); background: var(--color-primary); color: #0d352d; }
.todo-detail-empty {
  min-height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 20px;
  text-align: center;
}
.todo-detail-empty-icon { color: var(--color-primary); font-size: 1.8rem; }
.todo-detail-empty > strong { font-size: 0.72rem; }
.todo-detail-empty > p { max-width: 240px; color: var(--color-ink-3); font-size: 0.59rem; line-height: 1.6; }
.todo-detail-tips { display: flex; flex-direction: column; gap: 4px; margin: 5px 0; color: var(--color-ink-3); font-size: 0.54rem; }
.todo-detail-tips span { display: flex; align-items: center; justify-content: center; gap: 5px; }
.todo-focus-block {
  width: 100%;
  margin-top: 8px;
  padding: 9px;
  border: 1px solid var(--color-border);
  border-radius: 9px;
  background: color-mix(in srgb, var(--color-surface-soft) 46%, transparent);
  text-align: left;
}
.todo-focus-block > div { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 5px; }
.todo-focus-block > div strong { font-size: 0.59rem; }
.todo-focus-block > div span { color: var(--color-ink-3); font-size: 0.52rem; }
.todo-focus-block button {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding: 6px 4px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--color-ink-2);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
}
.todo-focus-block button:hover { background: var(--color-surface); }
.todo-focus-block button span { font-size: 0.58rem; font-weight: 600; }
.todo-focus-block button span.overdue { color: var(--color-danger); }
.todo-focus-block button small { color: var(--color-ink-3); font-size: 0.49rem; }
.todo-focus-block > p { color: var(--color-ink-3); font-size: 0.54rem; text-align: center; }

/* iOS grouped visual language */
.todo-page {
  --color-bg: #F2F2F7;
  --color-surface: #FFFFFF;
  --color-surface-soft: #F7F7FA;
  --color-border: #E5E5EA;
  --color-line: #D1D1D6;
  --color-ink: #000000;
  --color-ink-2: rgba(60, 60, 67, 0.68);
  --color-ink-3: #8E8E93;
  --color-danger: #FF3B30;
  --ios-fill: rgba(118, 118, 128, 0.12);
  --ios-fill-strong: rgba(118, 118, 128, 0.2);
  --ios-shadow: 0 1px 2px rgba(0, 0, 0, 0.03), 0 8px 28px rgba(15, 23, 42, 0.045);
  font-family: -apple-system, BlinkMacSystemFont, "SF Pro Display", "SF Pro Text", "PingFang SC", "Helvetica Neue", sans-serif;
  background: var(--color-bg);
}
html.dark .todo-page {
  --color-bg: #000000;
  --color-surface: #1C1C1E;
  --color-surface-soft: #2C2C2E;
  --color-border: #38383A;
  --color-line: #38383A;
  --color-ink: #FFFFFF;
  --color-ink-2: rgba(235, 235, 245, 0.64);
  --color-ink-3: #8E8E93;
  --color-danger: #FF453A;
  --ios-fill: rgba(118, 118, 128, 0.24);
  --ios-fill-strong: rgba(118, 118, 128, 0.34);
  --ios-shadow: 0 1px 2px rgba(0, 0, 0, 0.28), 0 10px 30px rgba(0, 0, 0, 0.2);
}
.todo-page-header {
  padding: 26px 28px 17px;
}
.todo-eyebrow {
  margin-bottom: 5px;
  color: var(--color-primary-hover);
  font-size: 0.72rem;
  font-weight: 720;
  letter-spacing: 0.045em;
}
.todo-sync-mark {
  padding: 3px 8px;
  font-size: 0.66rem;
  font-weight: 620;
}
.todo-title-line {
  gap: 14px;
}
.todo-title-line h1 {
  font-size: 2.125rem;
  font-weight: 760;
  letter-spacing: -0.035em;
  line-height: 1.05;
}
.todo-heading > p {
  margin-top: 7px;
  color: var(--color-ink-2);
  font-size: 0.88rem;
  line-height: 1.45;
}
.todo-project-select {
  min-height: 36px;
  max-width: 170px;
  padding: 0 11px;
  border: 0;
  border-radius: 10px;
  background-color: var(--ios-fill);
  color: var(--color-ink);
  font-size: 0.88rem;
  font-weight: 590;
}
.todo-header-actions {
  gap: 9px;
}
.todo-shortcut {
  font-size: 0.72rem;
}
.todo-back-btn {
  min-height: 36px;
  padding: 0 14px;
  border: 0;
  border-radius: 999px;
  background: var(--ios-fill);
  color: var(--color-ink);
  font-size: 0.84rem;
  font-weight: 590;
}
.todo-back-btn:active { transform: scale(0.98); }

.todo-overview {
  gap: 0;
  padding: 0 28px 16px;
  border-radius: 18px;
  background: var(--color-surface);
  box-shadow: var(--ios-shadow);
}
.todo-overview {
  margin: 0 28px 12px;
  padding: 4px;
}
.todo-overview button {
  min-height: 78px;
  padding: 13px 15px;
  border: 0;
  border-radius: 14px;
  background: transparent;
  color: var(--color-ink-2);
}
.todo-overview button + button {
  border-radius: 0;
  box-shadow: inset 1px 0 0 var(--color-line);
}
.todo-overview button:first-child { border-radius: 14px 0 0 14px; }
.todo-overview button:last-child { border-radius: 0 14px 14px 0; }
.todo-overview button:hover { transform: none; background: var(--ios-fill); }
.todo-overview button.active { background: var(--color-primary-soft); box-shadow: none; }
.todo-overview button span { font-size: 0.8rem; font-weight: 590; }
.todo-overview button strong { font-size: 1.75rem; font-weight: 720; letter-spacing: -0.025em; }
.todo-overview button small { margin-top: 3px; font-size: 0.7rem; }

.todo-quick-capture {
  grid-template-columns: 34px minmax(180px, 1fr) 142px 132px 185px auto;
  gap: 7px;
  margin: 20px 28px 16px;
  padding: 8px;
  border: 0;
  border-radius: 18px;
  background: var(--color-surface);
  box-shadow: var(--ios-shadow);
}
.todo-capture-plus {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: var(--color-primary-soft);
  font-size: 1.18rem;
}
.todo-quick-capture input,
.todo-quick-capture select {
  height: 36px;
  padding: 0 10px;
  border: 0;
  border-radius: 10px;
  background: var(--ios-fill);
  color: var(--color-ink);
  font-size: 0.88rem;
}
.todo-capture-title {
  font-size: 0.94rem !important;
  font-weight: 530;
}
.todo-add-task-btn {
  height: 36px;
  padding: 0 16px;
  border-radius: 999px;
  color: #07372E;
  font-size: 0.84rem;
  font-weight: 650;
}

.todo-page-body {
  grid-template-columns: 214px minmax(380px, 1fr) 340px;
  gap: 12px;
  padding: 0 16px 16px;
}
.todo-scope-rail,
.todo-board,
.todo-detail-pane {
  border: 0;
  border-radius: 18px;
  background: var(--color-surface);
  box-shadow: var(--ios-shadow);
}
.todo-scope-rail {
  padding: 11px 10px;
}
.scope-section + .scope-section {
  margin-top: 16px;
  padding-top: 15px;
}
.scope-section-title {
  padding: 0 8px 8px;
  color: var(--color-ink-3);
  font-size: 0.7rem;
  font-weight: 590;
  letter-spacing: 0.02em;
}
.scope-section-title button {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  font-size: 1rem;
}
.scope-item {
  min-height: 42px;
  gap: 9px;
  padding: 7px 9px;
  border-radius: 11px;
  font-size: 0.88rem;
  font-weight: 520;
}
.scope-item:hover { background: var(--ios-fill); }
.scope-item.active {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.scope-item b {
  font-size: 0.76rem;
  font-weight: 520;
}
.scope-glyph {
  width: 22px;
  height: 22px;
  flex-basis: 22px;
  border-radius: 7px;
  background: var(--color-primary-soft);
  font-size: 0.72rem;
}
.scope-item.danger .scope-glyph {
  background: color-mix(in srgb, var(--color-danger) 10%, transparent);
}
.scope-list-row.active .scope-item {
  background: var(--color-primary-soft);
}
.scope-list-dot {
  width: 8px;
  height: 8px;
  flex-basis: 8px;
}
.scope-list-edit {
  width: 32px;
  height: 32px;
  border-radius: 50%;
}
.scope-empty,
.scope-source-note {
  padding: 8px 9px;
  font-size: 0.7rem;
}

.todo-board-toolbar {
  min-height: 62px;
  gap: 9px;
  padding: 12px 15px;
  border-bottom: 1px solid var(--color-line);
}
.todo-board-toolbar h2 {
  font-size: 1.08rem;
  font-weight: 680;
  letter-spacing: -0.015em;
}
.todo-board-toolbar > div:first-child span {
  font-size: 0.72rem;
}
.todo-board-tools {
  gap: 7px;
}
.todo-search {
  flex-basis: 180px;
}
.todo-search > span {
  left: 11px;
}
.todo-search input,
.todo-board-tools > select {
  height: 36px;
  border: 0;
  border-radius: 10px;
  background-color: var(--ios-fill);
  color: var(--color-ink);
  font-size: 0.82rem;
}
.todo-search input { padding-left: 29px; }
.todo-board-tools > select { max-width: 118px; padding: 0 9px; }
.todo-clear-filter {
  height: 34px;
  padding: 0 10px;
  border-radius: 999px;
  color: var(--color-ink-2);
  font-size: 0.76rem;
}
.todo-view-tabs {
  min-height: 36px;
  padding: 3px;
  border-radius: 10px;
  background: var(--ios-fill);
}
.todo-view-tabs button {
  height: 30px;
  padding: 0 11px;
  border-radius: 8px;
  font-size: 0.76rem;
  font-weight: 560;
}
.todo-view-tabs button.active {
  background: var(--color-surface);
  color: var(--color-ink);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.14);
}
.todo-quadrant-group-picker {
  min-height: 36px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0 9px;
  border-radius: 10px;
  background: var(--ios-fill);
  color: var(--color-ink-3);
  font-size: 0.72rem;
  white-space: nowrap;
}
.todo-quadrant-group-picker select {
  max-width: 132px;
  height: 28px;
  padding: 0 4px;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--color-ink);
  font: inherit;
  font-size: 0.76rem;
}
.todo-status-filter {
  display: inline-flex;
  padding: 3px;
  border-radius: 10px;
  background: var(--ios-fill);
}
.todo-status-filter button {
  min-height: 30px;
  padding: 0 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--color-ink-2);
  cursor: pointer;
  font: 560 0.74rem var(--font-family);
}
.todo-status-filter button.active {
  background: var(--color-surface);
  color: var(--color-ink);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.14);
}
.todo-bulk-bar {
  min-height: 48px;
  padding: 6px 12px;
  background: color-mix(in srgb, var(--color-primary) 7%, var(--color-surface));
}
.todo-bulk-bar label { font-size: 0.76rem; }
.todo-bulk-bar button,
.todo-bulk-bar select {
  min-height: 34px;
  border: 0;
  border-radius: 9px;
  background: var(--ios-fill);
  font-size: 0.75rem;
}

.todo-page-list {
  padding: 12px 14px 16px;
}
.todo-task-section + .todo-task-section {
  margin-top: 18px;
}
.todo-task-section > header {
  padding: 2px 8px 8px;
}
.todo-task-section h3 {
  font-size: 0.94rem;
  font-weight: 630;
}
.todo-task-section header span {
  font-size: 0.7rem;
}
.todo-task-table {
  border: 0;
  border-radius: 15px;
  background: var(--color-surface);
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--color-line) 62%, transparent);
}
.todo-page-task {
  position: relative;
  min-height: 58px;
  grid-template-columns: 24px 28px minmax(0, 1fr) auto 102px;
  gap: 9px;
  padding: 9px 12px;
  border-left: 0;
}
.todo-page-task + .todo-page-task {
  border-top: 0;
}
.todo-page-task + .todo-page-task::before {
  content: "";
  position: absolute;
  top: 0;
  right: 0;
  left: 73px;
  height: 1px;
  background: var(--color-line);
}
.todo-page-task:hover { background: var(--ios-fill); }
.todo-page-task.selected { background: var(--color-primary-soft); }
.todo-page-status {
  width: 26px;
  height: 26px;
  border-width: 1.8px;
  font-size: 0.7rem;
}
.todo-page-task-main { gap: 4px; }
.todo-page-task-title {
  font-size: 1.0625rem;
  font-weight: 560;
  line-height: 1.32;
}
.todo-page-task-meta { gap: 5px; }
.page-chip {
  max-width: 150px;
  padding: 2px 7px;
  background: var(--ios-fill);
  font-size: 0.71rem;
}
.page-chip.tag {
  background: var(--color-primary-soft);
}
.todo-priority-label {
  padding: 3px 8px;
  font-size: 0.7rem;
  font-weight: 560;
}
.todo-page-due {
  color: var(--color-ink-2);
  font-size: 0.7rem;
}
.todo-inline-title-input {
  height: 34px;
  border: 0;
  border-radius: 8px;
  background: var(--ios-fill);
  font-size: 1.0625rem;
}
.todo-board-empty strong { font-size: 0.95rem; }
.todo-board-empty span { font-size: 0.78rem; }

.todo-wide-timeline,
.todo-large-quadrants {
  padding: 12px;
}
.todo-timeline-column {
  border: 0;
  border-radius: 14px;
  background: var(--color-surface-soft);
}
.todo-timeline-column > header {
  min-height: 54px;
  padding: 10px 11px;
}
.todo-timeline-column header strong { font-size: 0.84rem; }
.todo-timeline-column header span { font-size: 0.67rem; }
.todo-timeline-column header b { font-size: 0.72rem; }
.todo-timeline-cards { padding: 7px; gap: 7px; }
.todo-timeline-card {
  min-height: 72px;
  padding: 10px;
  border: 0;
  border-radius: 12px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}
.todo-timeline-card > span { font-size: 0.86rem; font-weight: 560; }
.todo-timeline-card small { font-size: 0.66rem; }
.todo-timeline-card i { font-size: 0.62rem; }
.todo-large-quadrant {
  padding: 13px;
  border: 0;
  border-radius: 15px;
  background: var(--color-surface-soft);
  transition:
    background 160ms var(--ease-ios),
    box-shadow 160ms var(--ease-ios);
}
.todo-large-quadrant.is-drop-target {
  background: color-mix(in srgb, var(--color-primary) 12%, var(--color-surface));
  box-shadow: inset 0 0 0 2px color-mix(in srgb, var(--color-primary) 62%, transparent);
}
.todo-large-quadrant > header { padding-bottom: 10px; }
.todo-large-quadrant h3 { font-size: 0.92rem; font-weight: 650; }
.todo-large-quadrant header span,
.todo-large-quadrant header b { font-size: 0.68rem; }
.todo-quadrant-card {
  min-height: 52px;
  padding: 9px 10px;
  border: 0;
  border-radius: 11px;
  background: var(--color-surface);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.06);
  cursor: grab;
  touch-action: manipulation;
}
.todo-quadrant-card:active { cursor: grabbing; }
.todo-quadrant-card.is-dragging {
  opacity: 0.42;
  transform: scale(0.98);
}
.todo-quadrant-card strong { font-size: 0.82rem; font-weight: 560; }
.todo-quadrant-card small { font-size: 0.65rem; }
.todo-large-quadrant-empty { font-size: 0.72rem; }

.todo-detail-form > header {
  min-height: 58px;
  padding: 11px 15px;
}
.todo-detail-form > header span { font-size: 0.96rem; font-weight: 650; }
.todo-detail-form > header small { font-size: 0.7rem; }
.todo-detail-form > header button {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: var(--ios-fill);
}
.todo-detail-scroll {
  gap: 13px;
  padding: 14px 15px;
}
.todo-page-field {
  gap: 5px;
  color: var(--color-ink-2);
  font-size: 0.75rem;
}
.todo-page-field > span { font-weight: 560; }
.todo-page-field input,
.todo-page-field select {
  height: 38px;
  padding: 0 10px;
  border: 0;
  border-radius: 10px;
  background: var(--ios-fill);
  font-size: 0.9rem;
}
.todo-page-field textarea {
  min-height: 100px;
  padding: 10px;
  border: 0;
  border-radius: 10px;
  background: var(--ios-fill);
  font-size: 0.9rem;
}
.todo-important-toggle { font-size: 0.8rem; }
.todo-page-recurrence button {
  min-height: 32px;
  padding: 0 10px;
  border: 0;
  background: var(--ios-fill);
  color: var(--color-ink-2);
  font-size: 0.72rem;
}
.todo-page-recurrence button.active {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.todo-due-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 3px;
}
.todo-due-presets button,
.todo-tag-options button,
.todo-selected-tags button {
  min-height: 29px;
  padding: 0 9px;
  border: 0;
  border-radius: 999px;
  background: var(--ios-fill);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 540 0.7rem var(--font-family);
  transition: background 140ms ease, color 140ms ease, transform 100ms ease;
}
.todo-due-presets button:hover,
.todo-tag-options button:hover,
.todo-selected-tags button:hover {
  background: var(--ios-fill-strong);
}
.todo-due-presets button:active,
.todo-tag-options button:active,
.todo-selected-tags button:active {
  transform: scale(0.97);
}
.todo-due-presets button.active {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.todo-due-presets button.clear {
  background: transparent;
  color: var(--color-danger);
}
.todo-selected-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 4px;
}
.todo-selected-tags button.selected {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.todo-selected-tags button.selected span {
  margin-left: 2px;
  color: var(--color-ink-3);
}
.todo-tag-assist {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 5px;
  padding: 8px;
  border-radius: 11px;
  background: var(--ios-fill);
}
.todo-tag-assist > div {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.todo-tag-assist-label {
  color: var(--color-ink-3);
  font-size: 0.67rem;
  font-weight: 560;
}
.todo-tag-options {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.todo-tag-options button {
  min-height: 27px;
  padding: 0 8px;
  background: var(--color-surface);
  font-size: 0.67rem;
}
.todo-tag-options button.smart {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.todo-page-subtasks {
  gap: 7px;
  padding: 11px;
  border: 0;
  border-radius: 12px;
  background: var(--ios-fill);
}
.todo-page-subtasks-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 2px;
  color: var(--color-ink-2);
  font-size: 0.75rem;
  font-weight: 560;
}
.todo-page-subtasks-head small {
  color: var(--color-primary-hover);
  font-size: 0.68rem;
}
.todo-page-subtask input:not([type="checkbox"]),
.todo-page-subtask-add input {
  height: 34px;
  border: 0;
  border-radius: 8px;
  background: var(--color-surface);
  font-size: 0.8rem;
}
.todo-page-subtask button,
.todo-page-subtask-add button {
  height: 34px;
  border-radius: 8px;
  font-size: 0.72rem;
}
.todo-detail-form > footer {
  gap: 9px;
  padding: 10px 15px;
}
.todo-detail-form > footer button {
  min-height: 38px;
  border: 0;
  border-radius: 999px;
  background: var(--ios-fill);
  color: var(--color-ink);
  font-size: 0.82rem;
  font-weight: 560;
}
.todo-detail-form > footer button.delete {
  background: transparent;
  color: var(--color-danger);
}
.todo-detail-form > footer button.primary {
  background: var(--color-primary);
  color: #07372E;
  font-weight: 650;
}
.todo-detail-empty {
  gap: 10px;
  padding: 24px;
}
.todo-detail-empty-icon {
  width: 44px;
  height: 44px;
  display: grid;
  place-items: center;
  border-radius: 13px;
  background: var(--color-primary-soft);
  font-size: 1.5rem;
}
.todo-detail-empty > strong {
  font-size: 0.96rem;
  font-weight: 650;
}
.todo-detail-empty > p {
  max-width: 255px;
  color: var(--color-ink-2);
  font-size: 0.76rem;
  line-height: 1.55;
}
.todo-detail-tips {
  gap: 6px;
  font-size: 0.7rem;
}
.todo-focus-block {
  margin-top: 12px;
  padding: 12px;
  border: 0;
  border-radius: 14px;
  background: var(--ios-fill);
}
.todo-focus-block > div strong { font-size: 0.78rem; }
.todo-focus-block > div span { font-size: 0.68rem; }
.todo-focus-block button { min-height: 44px; padding: 8px; }
.todo-focus-block button:hover { background: var(--color-surface); }
.todo-focus-block button span { font-size: 0.78rem; font-weight: 540; }
.todo-focus-block button small { font-size: 0.66rem; }
.todo-focus-block > p { font-size: 0.7rem; }

.todo-quick-editor-backdrop {
  position: fixed;
  z-index: 1190;
  inset: 0;
  padding: 0;
  border: 0;
  background: transparent;
}
.todo-quick-editor {
  position: fixed;
  z-index: 1200;
  width: 210px;
  padding: 6px;
  border: 1px solid var(--color-border);
  border-radius: 14px;
  background: var(--color-surface);
  box-shadow: 0 18px 44px rgba(15, 23, 42, 0.22);
}
.todo-quick-editor-head {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 7px 9px 8px;
  border-bottom: 1px solid var(--color-line);
}
.todo-quick-editor-head strong {
  color: var(--color-ink);
  font-size: 0.78rem;
}
.todo-quick-editor-head small {
  overflow: hidden;
  color: var(--color-ink-3);
  font-size: 0.65rem;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-quick-editor > button {
  width: 100%;
  min-height: 38px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 0 10px;
  border: 0;
  border-radius: 9px;
  background: transparent;
  color: var(--color-ink);
  cursor: pointer;
  font: 520 0.78rem var(--font-family);
  text-align: left;
}
.todo-quick-editor > button:hover { background: var(--ios-fill); }
.todo-quick-editor > button.active {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.todo-quick-editor > button i {
  color: var(--color-primary-hover);
  font-style: normal;
}

.todo-scope-sheet-done,
.todo-mobile-backdrop,
.todo-ios-tabbar {
  display: none;
}
.todo-mobile-titlebar { display: none; }

@media (max-width: 1260px) {
  .todo-page-body { grid-template-columns: 190px minmax(360px, 1fr) 300px; }
  .todo-search input { width: 130px; }
  .todo-board-tools > select { max-width: 86px; }
}
@media (max-width: 1060px) {
  .todo-page-body { grid-template-columns: 190px minmax(0, 1fr); }
  .todo-detail-pane {
    position: absolute;
    z-index: 20;
    top: 0;
    right: 10px;
    bottom: 10px;
    width: min(350px, calc(100% - 210px));
    display: none;
    box-shadow: 0 18px 50px rgba(15, 23, 42, 0.2);
  }
  .todo-detail-pane.is-open { display: block; }
  .todo-quick-capture { grid-template-columns: 26px minmax(160px, 1fr) 120px 110px auto; }
  .todo-quick-capture input[type="datetime-local"] { display: none; }
}
@media (max-width: 820px) {
  .todo-page {
    position: relative;
    overflow: clip;
  }
  .todo-mobile-titlebar {
    display: flex;
    align-items: flex-end;
    justify-content: space-between;
    gap: 12px;
    flex: 0 0 auto;
    padding: calc(20px + env(safe-area-inset-top)) 16px 12px;
  }
  .todo-mobile-titlebar > div {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 5px;
  }
  .todo-mobile-titlebar > div > span {
    color: var(--color-primary);
    font: 720 0.72rem/1.2 var(--font-mono);
    letter-spacing: 0.045em;
  }
  .todo-mobile-titlebar h1 {
    font-family: var(--font-display);
    font-size: 2.125rem;
    font-weight: 760;
    letter-spacing: -0.035em;
    line-height: 1.05;
  }
  .todo-mobile-scope-button {
    min-height: 40px;
    display: inline-flex;
    align-items: center;
    gap: 5px;
    padding: 0 13px;
    border: 0;
    border-radius: 999px;
    background: var(--fill-secondary, var(--color-surface-soft));
    color: var(--color-primary);
    font: 580 0.74rem var(--font-family);
  }

  .todo-scope-chevron {
    width: 17px;
    height: 17px;
    flex: 0 0 17px;
    fill: none;
    stroke: currentColor;
    stroke-width: 1.7;
    stroke-linecap: round;
    stroke-linejoin: round;
  }
  .todo-page-header {
    padding: calc(12px + env(safe-area-inset-top)) 16px 10px;
  }
  .todo-eyebrow {
    margin-bottom: 5px;
    font-size: 0.61rem;
  }
  .todo-sync-mark {
    font-size: 0.56rem;
  }
  .todo-title-line {
    gap: 8px;
  }
  .todo-title-line h1 {
    flex: 1;
    font-size: 2.125rem;
    line-height: 1.12;
    letter-spacing: -0.035em;
    white-space: normal;
  }
  .todo-title-desktop { display: none; }
  .todo-title-mobile { display: inline; }
  .todo-heading > p { display: none; }
  .todo-project-select {
    min-height: 44px;
    max-width: 122px;
    padding: 0 10px;
    font-size: 16px;
  }
  .todo-header-actions .todo-shortcut { display: none; }
  .todo-back-btn {
    width: 44px;
    min-height: 44px;
    padding: 0;
    overflow: hidden;
    border-radius: 22px;
    font-size: 0;
  }
  .todo-back-btn::before {
    content: "‹";
    font-size: 1.4rem;
    font-weight: 500;
  }
  .todo-overview {
    display: flex;
    gap: 0;
    margin: 0 16px 10px;
    padding: 4px;
    overflow-x: auto;
    scroll-snap-type: x proximity;
    scrollbar-width: none;
  }
  .todo-overview::-webkit-scrollbar { display: none; }
  .todo-overview button {
    min-width: 132px;
    min-height: 72px;
    flex: 0 0 132px;
    padding: 11px 12px;
    scroll-snap-align: start;
  }
  .todo-overview button strong { font-size: 1.5rem; }
  .todo-quick-capture {
    margin: 0 16px 10px;
    min-height: 56px;
    grid-template-columns: 32px minmax(0, 1fr) auto;
    border-radius: 16px;
  }
  .todo-quick-capture select,
  .todo-quick-capture input[type="datetime-local"] { display: none; }
  .todo-quick-capture input,
  .todo-quick-capture select {
    min-height: 44px;
    font-size: 17px;
  }
  .todo-capture-plus {
    width: 32px;
    height: 32px;
    border-radius: 10px;
    font-size: 1.35rem;
  }
  .todo-add-task-btn {
    min-height: 44px;
    padding: 0 15px;
    border-radius: 22px;
    font-size: 0.72rem;
  }
  .todo-page-body {
    grid-template-columns: 1fr;
    padding: 0 8px 10px;
  }
  .todo-scope-rail,
  .todo-board,
  .todo-detail-pane {
    border-radius: 16px;
  }
  .todo-scope-rail {
    position: absolute;
    z-index: 90;
    right: 8px;
    bottom: calc(78px + env(safe-area-inset-bottom));
    left: 8px;
    max-height: min(74dvh, 560px);
    padding: 10px;
    display: block;
    opacity: 0;
    pointer-events: none;
    transform: translateY(calc(100% + 24px));
    transition: transform 280ms cubic-bezier(0.32, 0.72, 0, 1), opacity 180ms ease;
    box-shadow: 0 22px 60px rgba(15, 23, 42, 0.24);
  }
  .todo-scope-rail.is-mobile-open {
    opacity: 1;
    pointer-events: auto;
    transform: translateY(0);
  }
  .todo-scope-sheet-done {
    position: sticky;
    z-index: 2;
    top: 0;
    width: 100%;
    min-height: 44px;
    display: block;
    margin-bottom: 6px;
    border: 0;
    border-radius: 12px;
    background: color-mix(in srgb, var(--color-primary) 9%, var(--color-surface));
    color: var(--color-primary-hover);
    cursor: pointer;
    font: 650 0.92rem var(--font-family);
  }
  .scope-item { min-height: 44px; font-size: 1rem; }
  .scope-section-title { font-size: 0.72rem; }
  .scope-list-edit { width: 36px; height: 44px; opacity: 0.8; }
  .todo-board-toolbar {
    min-height: auto;
    gap: 8px;
    padding: 10px;
  }
  .todo-board-toolbar h2 {
    font-size: 1.05rem;
  }
  .todo-board-tools {
    flex-wrap: nowrap;
    justify-content: flex-start;
    overflow-x: auto;
    padding-bottom: 2px;
    scrollbar-width: none;
  }
  .todo-board-tools::-webkit-scrollbar { display: none; }
  .todo-search {
    flex: 0 0 210px;
  }
  .todo-search input,
  .todo-board-tools > select {
    height: 44px;
    max-width: none;
    font-size: 16px;
  }
  .todo-board-tools > select { flex: 0 0 134px; }
  .todo-quadrant-group-picker {
    min-height: 44px;
    flex: 0 0 170px;
  }
  .todo-quadrant-group-picker select {
    max-width: 118px;
    height: 38px;
    font-size: 16px;
  }
  .todo-status-filter { flex: 0 0 auto; }
  .todo-status-filter button {
    min-height: 38px;
    padding: 0 11px;
    font-size: 0.78rem;
  }
  .todo-clear-filter {
    min-height: 44px;
    padding: 0 12px;
    font-size: 0.8rem;
  }
  .todo-view-tabs {
    display: inline-flex;
    flex: 0 0 auto;
  }
  .todo-bulk-bar {
    min-height: 52px;
    overflow-x: auto;
  }
  .todo-bulk-bar button,
  .todo-bulk-bar select {
    min-height: 40px;
    font-size: 0.75rem;
  }
  .todo-page-list {
    padding: 8px 8px calc(92px + env(safe-area-inset-bottom));
  }
  .todo-page-task {
    min-height: 60px;
    grid-template-columns: 42px minmax(0, 1fr) 72px;
    gap: 6px;
    padding: 8px;
  }
  .todo-select-check {
    display: none;
  }
  .todo-page-status {
    width: 40px;
    height: 40px;
  }
  .todo-page-task-title {
    font-size: 1.0625rem;
    line-height: 1.3;
    white-space: normal;
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
  }
  .todo-page-task-meta { gap: 4px; }
  .todo-inline-subtask {
    min-height: 44px;
    font-size: 0.9rem;
  }
  .todo-inline-subtask input {
    width: 18px;
    height: 18px;
    flex-basis: 18px;
  }
  .page-chip { font-size: 0.68rem; }
  .todo-priority-label { display: none; }
  .todo-page-due { font-size: 0.68rem; }
  .todo-inline-title-input {
    min-height: 44px;
    font-size: 17px;
  }
  .todo-timeline-columns {
    grid-auto-columns: minmax(220px, 84vw);
  }
  .todo-wide-timeline {
    padding: 8px 8px calc(92px + env(safe-area-inset-bottom));
  }
  .todo-timeline-card {
    min-height: 48px;
    padding: 10px;
  }
  .todo-timeline-card > span { font-size: 0.9rem; }
  .todo-large-quadrants {
    grid-template-columns: 1fr;
    grid-template-rows: none;
    gap: 10px;
    overflow-y: auto;
    padding: 8px 8px calc(92px + env(safe-area-inset-bottom));
  }
  .todo-large-quadrant {
    min-height: 230px;
    border-radius: 14px;
  }
  .todo-large-quadrant h3 { font-size: 0.95rem; }
  .todo-quadrant-add-trigger {
    width: 40px;
    height: 40px;
    font-size: 1.15rem;
  }
  .todo-quadrant-card {
    min-height: 44px;
    padding: 10px;
  }
  .todo-quadrant-card-status {
    width: 28px;
    height: 28px;
    margin-top: 0;
    flex-basis: 28px;
    font-size: 0.78rem;
  }
  .todo-quadrant-card strong { font-size: 0.9rem; }
  .todo-quadrant-add-row {
    min-height: 44px;
    font-size: 0.82rem;
  }
  .todo-quadrant-add-form input,
  .todo-quadrant-add-form button {
    min-height: 44px;
    font-size: 16px;
  }
  .todo-quadrant-add-form button.quiet {
    width: auto;
    min-width: 44px;
  }
  .todo-quick-editor {
    width: min(240px, calc(100vw - 20px));
  }
  .todo-quick-editor > button { min-height: 44px; }
  .todo-mobile-backdrop {
    position: absolute;
    z-index: 80;
    inset: 0;
    display: block;
    border: 0;
    background: rgba(0, 0, 0, 0.28);
    cursor: pointer;
  }
  .todo-mobile-backdrop.detail-backdrop { z-index: 85; }
  .todo-detail-pane {
    position: absolute;
    z-index: 95;
    top: auto;
    right: 8px;
    bottom: calc(78px + env(safe-area-inset-bottom));
    left: 8px;
    width: auto;
    height: min(82dvh, 720px);
    max-height: min(82dvh, 720px);
    display: block;
    border-radius: 24px;
    opacity: 0;
    pointer-events: none;
    transform: translateY(calc(100% + 24px));
    transition: transform 300ms cubic-bezier(0.32, 0.72, 0, 1), opacity 180ms ease;
    box-shadow: 0 24px 70px rgba(15, 23, 42, 0.3);
  }
  .todo-detail-pane.is-open {
    opacity: 1;
    pointer-events: auto;
    transform: translateY(0);
  }
  .todo-detail-form::before {
    content: "";
    width: 36px;
    height: 5px;
    flex: 0 0 5px;
    align-self: center;
    margin-top: 7px;
    border-radius: 999px;
    background: var(--separator, var(--color-border));
  }
  .todo-detail-form > header {
    min-height: 52px;
    padding: 8px 14px;
  }
  .todo-detail-form > header span { font-size: 1rem; }
  .todo-detail-form > header button {
    width: 44px;
    height: 44px;
    border-radius: 22px;
    font-size: 1rem;
  }
  .todo-detail-scroll { padding: 12px 14px 18px; gap: 12px; }
  .todo-page-field { font-size: 0.82rem; }
  .todo-page-field input,
  .todo-page-field select {
    min-height: 44px;
    padding: 0 10px;
    font-size: 17px;
  }
  .todo-page-field textarea {
    min-height: 110px;
    padding: 10px;
    font-size: 17px;
  }
  .todo-important-toggle { min-height: 44px; font-size: 0.95rem; }
  .todo-page-recurrence button {
    min-height: 40px;
    padding: 0 12px;
    font-size: 0.82rem;
  }
  .todo-due-presets button,
  .todo-tag-options button,
  .todo-selected-tags button {
    min-height: 38px;
    padding: 0 11px;
    font-size: 0.78rem;
  }
  .todo-tag-assist { padding: 10px; }
  .todo-tag-assist-label { font-size: 0.76rem; }
  .todo-page-subtask input:not([type="checkbox"]),
  .todo-page-subtask-add input {
    min-height: 44px;
    font-size: 17px;
  }
  .todo-page-subtasks-head { font-size: 0.9rem; }
  .todo-page-subtask button,
  .todo-page-subtask-add button { min-width: 44px; height: 44px; }
  .todo-detail-form > footer {
    padding: 8px 14px calc(8px + env(safe-area-inset-bottom));
  }
  .todo-detail-form > footer button {
    min-height: 44px;
    padding: 0 14px;
    border-radius: 22px;
    font-size: 0.88rem;
  }
  .todo-detail-empty {
    min-height: min(82dvh, 720px);
    padding: 24px;
  }
  .todo-ios-tabbar {
    position: absolute;
    z-index: 60;
    right: 0;
    bottom: 0;
    left: 0;
    min-height: calc(49px + env(safe-area-inset-bottom));
    display: grid;
    grid-template-columns: repeat(5, minmax(0, 1fr));
    padding: 4px 6px env(safe-area-inset-bottom);
    border-top: 1px solid color-mix(in srgb, var(--color-border) 88%, transparent);
    background: color-mix(in srgb, var(--color-surface) 96%, transparent);
    box-shadow: 0 -6px 24px rgba(15, 23, 42, 0.06);
  }
  .todo-ios-tabbar button {
    min-width: 0;
    min-height: 44px;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 2px;
    border: 0;
    border-radius: 10px;
    background: transparent;
    color: var(--color-ink-3);
    cursor: pointer;
    font: 500 0.62rem/1 var(--font-family);
  }
  .todo-ios-tabbar button:active { transform: scale(0.97); }
  .todo-ios-tabbar button.active { color: var(--color-primary-hover); }
  .ios-tab-symbol {
    min-height: 20px;
    display: grid;
    place-items: center;
    color: currentColor;
    font: 700 1rem/1 var(--font-family);
  }
  .ios-tab-symbol svg {
    width: 21px;
    height: 21px;
    fill: none;
    stroke: currentColor;
    stroke-width: 1.7;
    stroke-linecap: round;
    stroke-linejoin: round;
  }
  .todo-page.has-detail .todo-page-body {
    padding-bottom: 10px;
  }
  .todo-page.has-detail .todo-detail-pane {
    bottom: calc(78px + env(safe-area-inset-bottom));
  }
  .todo-scope-rail button:active,
  .todo-quick-capture button:active,
  .todo-page-task button:active,
  .todo-timeline-card:active,
  .todo-quadrant-card:active {
    transform: scale(0.98);
  }
}

@media (prefers-reduced-motion: reduce) {
  .todo-scope-rail,
  .todo-detail-pane,
  .todo-overview button {
    transition: opacity 160ms ease !important;
    transform: none !important;
  }
}

@media (prefers-contrast: more) {
  .todo-page-body,
  .todo-scope-rail,
  .todo-board,
  .todo-detail-pane,
  .todo-ios-tabbar {
    border-color: var(--color-ink-2);
    background: var(--color-surface);
  }
}
</style>
