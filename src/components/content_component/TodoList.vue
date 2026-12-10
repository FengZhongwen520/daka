<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref, watch, computed } from 'vue'
import { useWidgetDrag } from '../../composables/useWidgetDrag'
import DragBar from '../common/DragBar.vue'
import { notify } from '../../utils/feedback'

import { getCloudToken, getItem, refreshCloudStorage, setItem, storageMode } from '../../storage'
import { subscribeRealtime } from '../../services/realtime'
import {
  PRIORITY_LABEL,
  RECURRENCE_OPTIONS,
  RECURRENCE_LABEL,
  advanceDueAt,
  compareTodoByDue,
  formatDueAt,
  fromDateTimeLocal,
  isImportant,
  matchesTodoFilters,
  normalizeTodoGroup,
  normalizeTodoItem,
  toDateTimeLocal,
  type TodoFilters,
  type TodoGroup,
  type TodoItem,
  type TodoPriority,
  type TodoQuadrant,
  type TodoRecurrence,
  type TodoSubtask,
  type TodoStatus,
  type TodoViewMode,
} from './todo/model'

const props = defineProps<{ widgetId?: number; initialX?: number; initialY?: number }>()

// Persistence keys (per instance)
const key = `todo${props.widgetId != null ? '-' + props.widgetId : ''}`
const itemsKey = `${key}-items`
const titleKey = `${key}-title`
const groupsKey = `${key}-groups`

// Items — first run seeds 3 demo items to show the 3 states
const DEFAULT_ITEMS = [
  { id: 1, text: '用待办记录你的打卡', status: 'todo' },
  { id: 2, text: '点击圆圈切换状态', status: 'doing' },
  { id: 3, text: '完成一项任务 ✓', status: 'done' },
] .flatMap((item, index) => {
  const normalized = normalizeTodoItem(item, index + 1)
  return normalized ? [normalized] : []
})
let parsedRawItems: unknown[] | null = null
try {
  const raw = getItem(itemsKey)
  const parsed = raw ? JSON.parse(raw) : null
  parsedRawItems = Array.isArray(parsed) ? parsed : null
} catch { /* 忽略损坏数据 */ }
let parsedGroups: TodoGroup[] = []
try {
  const raw = getItem(groupsKey)
  const parsed = raw ? JSON.parse(raw) : null
  parsedGroups = Array.isArray(parsed)
    ? parsed.flatMap(group => {
        const normalized = normalizeTodoGroup(group)
        return normalized ? [normalized] : []
      })
    : []
} catch { /* 忽略损坏数据 */ }

const initialGroups = parsedGroups
if (initialGroups.length === 0 && parsedRawItems) {
  const legacyParents = new Set<number>()
  for (const item of parsedRawItems) {
    const candidate = item as Record<string, unknown>
    const parentId = Number(candidate.parentId)
    if (Number.isInteger(parentId)) legacyParents.add(parentId)
  }
  let legacyIndex = 1
  for (const parentId of legacyParents) {
    const numericIds = parsedRawItems.map((item) => Number((item as Record<string, unknown>).id))
    const id = Math.max(0, ...numericIds, ...initialGroups.map(group => group.id)) + legacyIndex
    initialGroups.push({ id, title: `清单 ${legacyIndex}`, collapsed: false })
    for (const item of parsedRawItems) {
      const candidate = item as Record<string, unknown>
      if (Number(candidate.id) === parentId || Number(candidate.parentId) === parentId) {
        candidate.groupId = id
        delete candidate.parentId
      }
    }
    legacyIndex++
  }
}

const initialItems = parsedRawItems
  ? parsedRawItems.flatMap((item, index) => {
      const normalized = normalizeTodoItem(item, index + 1)
      return normalized ? [normalized] : []
    })
  : DEFAULT_ITEMS

const items = ref<TodoItem[]>(initialItems)
const groups = ref<TodoGroup[]>(initialGroups)
let nextId = items.value.reduce((m, i) => Math.max(m, i.id), 0) + 1
let nextGroupId = groups.value.reduce((m, group) => Math.max(m, group.id), 0) + 1
let applyingExternalData = false
watch(items, (v) => {
  if (!applyingExternalData) setItem(itemsKey, JSON.stringify(v))
}, { deep: true })
watch(groups, (v) => {
  if (!applyingExternalData) setItem(groupsKey, JSON.stringify(v))
}, { deep: true })
if (initialGroups.length > 0 && !getItem(groupsKey)) {
  setItem(groupsKey, JSON.stringify(initialGroups))
  setItem(itemsKey, JSON.stringify(initialItems))
}

// Title
const savedTitle = JSON.parse(getItem(titleKey) || 'null')
const title = ref(savedTitle ?? '✅ 待办')
watch(title, (v) => setItem(titleKey, JSON.stringify(v)))

const statusLabel: Record<TodoStatus, string> = {
  todo: '待办',
  doing: '进行中',
  done: '已完成',
}

// Tabs: 待办(含进行中) / 已完成 — 已完成单独分页
const tab = ref<'active' | 'done'>('active')
const viewMode = ref<TodoViewMode>('list')
const filters = ref<TodoFilters>({
  date: 'all',
  priority: 'all',
  listId: 'all',
  tag: '',
})
const showFilters = ref(false)
const quadrantListId = ref<number | 'all'>('all')
const quadrantDraggingId = ref<number | null>(null)
const quadrantDragOver = ref<TodoQuadrant | null>(null)
const openQuadrantAdd = ref<TodoQuadrant | null>(null)
const quadrantDrafts = ref<Record<TodoQuadrant, string>>({
  do: '',
  plan: '',
  delegate: '',
  later: '',
})
const activeCount = computed(() => items.value.filter(i => i.status !== 'done').length)
const doneCount = computed(() => items.value.filter(i => i.status === 'done').length)
const availableTags = computed(() => [...new Set(items.value.flatMap(item => item.tags))].sort((a, b) => a.localeCompare(b, 'zh-CN')))
const hasActiveFilters = computed(() => (
  filters.value.date !== 'all'
  || filters.value.priority !== 'all'
  || filters.value.listId !== 'all'
  || filters.value.tag !== ''
))
const visibleItems = computed(() => {
  const statusItems = items.value.filter(item => (
    tab.value === 'done' ? item.status === 'done' : item.status !== 'done'
  ))
  return statusItems
    .filter(item => matchesTodoFilters(item, filters.value))
    .sort(compareTodoByDue)
})

interface VisibleTask {
  kind: 'task'
  item: TodoItem
  groupId?: number
}

interface VisibleGroup {
  kind: 'group'
  group: TodoGroup
  count: number
}

type VisibleTodo = VisibleTask | VisibleGroup

interface QuadrantColumn {
  key: TodoQuadrant
  title: string
  hint: string
  items: TodoItem[]
}

const visibleEntries = computed<VisibleTodo[]>(() => {
  const visibleIds = new Set(visibleItems.value.map(item => item.id))
  const entries: VisibleTodo[] = []
  const renderedGroups = new Set<number>()

  for (const item of visibleItems.value) {
    if (!visibleIds.has(item.id)) continue
    const group = item.groupId != null
      ? groups.value.find(candidate => candidate.id === item.groupId)
      : null

    if (!group) {
      entries.push({ kind: 'task', item })
      continue
    }
    if (renderedGroups.has(group.id)) continue
    renderedGroups.add(group.id)
    const members = visibleItems.value.filter(member => (
      member.groupId === group.id && visibleIds.has(member.id)
    ))
    entries.push({
      kind: 'group',
      group,
      count: members.length,
    })
    if (!group.collapsed) {
      for (const member of members) {
        entries.push({ kind: 'task', item: member, groupId: group.id })
      }
    }
  }
  return entries
})

const timelineItems = computed(() => visibleItems.value.slice().sort(compareTodoByDue))
const quadrantItems = computed(() => (
  quadrantListId.value === 'all'
    ? visibleItems.value
    : visibleItems.value.filter(item => item.groupId === quadrantListId.value)
))
const quadrantGroups = computed<QuadrantColumn[]>(() => {
  return [
    {
      key: 'do',
      title: '重要且紧急',
      hint: '立即处理',
      items: quadrantItems.value.filter(item => item.quadrant === 'do'),
    },
    {
      key: 'plan',
      title: '重要不紧急',
      hint: '安排时间',
      items: quadrantItems.value.filter(item => item.quadrant === 'plan'),
    },
    {
      key: 'delegate',
      title: '紧急不重要',
      hint: '快速处理',
      items: quadrantItems.value.filter(item => item.quadrant === 'delegate'),
    },
    {
      key: 'later',
      title: '不重要不紧急',
      hint: '有空再做',
      items: quadrantItems.value.filter(item => item.quadrant === 'later'),
    },
  ]
})

watch(groups, (nextGroups) => {
  if (
    quadrantListId.value !== 'all'
    && !nextGroups.some(group => group.id === quadrantListId.value)
  ) {
    quadrantListId.value = 'all'
  }
})

function moveItemToQuadrant(id: number, quadrant: TodoQuadrant) {
  const item = items.value.find(candidate => candidate.id === id)
  if (!item || item.quadrant === quadrant) return
  item.quadrant = quadrant
  item.important = quadrant === 'do' || quadrant === 'plan'
  item.updatedAt = new Date().toISOString()
}

function startQuadrantDrag(event: DragEvent, item: TodoItem) {
  quadrantDraggingId.value = item.id
  quadrantDragOver.value = null
  if (!event.dataTransfer) return
  event.dataTransfer.effectAllowed = 'move'
  event.dataTransfer.setData('text/plain', String(item.id))
}

function setQuadrantDragOver(event: DragEvent, quadrant: TodoQuadrant) {
  event.preventDefault()
  if (quadrantDraggingId.value == null) return
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
  quadrantDragOver.value = quadrant
}

function clearQuadrantDragOver(event: DragEvent, quadrant: TodoQuadrant) {
  const container = event.currentTarget as HTMLElement | null
  const related = event.relatedTarget as Node | null
  if (related && container?.contains(related)) return
  if (quadrantDragOver.value === quadrant) quadrantDragOver.value = null
}

function dropItemOnQuadrant(event: DragEvent, quadrant: TodoQuadrant) {
  event.preventDefault()
  const id = Number(event.dataTransfer?.getData('text/plain') || quadrantDraggingId.value)
  if (Number.isInteger(id)) moveItemToQuadrant(id, quadrant)
  endQuadrantDrag()
}

function endQuadrantDrag() {
  quadrantDraggingId.value = null
  quadrantDragOver.value = null
}

function beginQuadrantAdd(quadrant: TodoQuadrant) {
  tab.value = 'active'
  openQuadrantAdd.value = quadrant
  void nextTick(() => {
    document.querySelector<HTMLInputElement>(`[data-widget-quadrant-add="${props.widgetId}-${quadrant}"]`)?.focus()
  })
}

function cancelQuadrantAdd(quadrant: TodoQuadrant) {
  quadrantDrafts.value[quadrant] = ''
  if (openQuadrantAdd.value === quadrant) openQuadrantAdd.value = null
}

function addQuadrantItem(quadrant: TodoQuadrant) {
  const text = quadrantDrafts.value[quadrant].trim()
  if (!text) {
    document.querySelector<HTMLInputElement>(`[data-widget-quadrant-add="${props.widgetId}-${quadrant}"]`)?.focus()
    return
  }
  items.value.push({
    id: nextId++,
    text,
    status: 'todo',
    priority: 'none',
    important: quadrant === 'do' || quadrant === 'plan',
    quadrant,
    tags: [],
    recurrence: 'none',
    subtasks: [],
    groupId: quadrantListId.value !== 'all'
      ? quadrantListId.value
      : typeof filters.value.listId === 'number'
        ? filters.value.listId
        : undefined,
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
  })
  quadrantDrafts.value[quadrant] = ''
  notify('任务已添加', 'success')
  void nextTick(() => {
    document.querySelector<HTMLInputElement>(`[data-widget-quadrant-add="${props.widgetId}-${quadrant}"]`)?.focus()
  })
}

function toggleDoneInQuadrant(id: number) {
  const item = items.value.find(candidate => candidate.id === id)
  if (!item) return
  const previous = item.status
  item.status = previous === 'done' ? 'todo' : 'done'
  item.updatedAt = new Date().toISOString()
  if (previous !== 'done' && item.status === 'done') scheduleNextRecurrence(item)
  notify(item.status === 'done' ? '任务已完成' : '任务已恢复为待办', 'success')
}

const detailSubtaskLabel = computed(() => {
  const subtasks = detailDraft.value?.subtasks ?? []
  if (subtasks.length === 0) return '0/0'
  return `${subtasks.filter(subtask => subtask.done).length}/${subtasks.length}`
})

// Add / delete / cycle status / inline edit
const draft = ref('')
const addInputRef = ref<HTMLInputElement>()
const rootRef = ref<HTMLElement>()
const editingId = ref<number | null>(null)
const editDraft = ref('')
const editingGroupId = ref<number | null>(null)
const groupTitleDraft = ref('')
interface TodoDetailDraft {
  id: number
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
const detailDraft = ref<TodoDetailDraft | null>(null)
const newSubtask = ref('')
const todoTooltip = ref<{
  visible: boolean
  text: string
  left: number
  top: number
  placement: 'above' | 'below'
} | null>(null)
let todoTooltipTimer: number | null = null

function hideTodoTextTooltip() {
  if (todoTooltipTimer != null) {
    window.clearTimeout(todoTooltipTimer)
    todoTooltipTimer = null
  }
  if (todoTooltip.value) todoTooltip.value.visible = false
}

function showTodoTextTooltip(event: Event, text: string) {
  hideTodoTextTooltip()
  const row = event.currentTarget as HTMLElement
  const target = row.querySelector<HTMLElement>('.todo-text') || row
  todoTooltipTimer = window.setTimeout(() => {
    if (
      !target.isConnected
      || !text.trim()
      || target.scrollHeight <= target.clientHeight + 1
    ) return
    const rect = target.getBoundingClientRect()
    const maxWidth = Math.min(320, window.innerWidth - 24)
    const left = Math.min(Math.max(12, rect.left), window.innerWidth - maxWidth - 12)
    const placement = rect.top > 110 ? 'above' : 'below'
    todoTooltip.value = {
      visible: true,
      text: text.trim(),
      left,
      top: placement === 'above' ? rect.top - 8 : rect.bottom + 8,
      placement,
    }
  }, 320)
}

function addItem() {
  const text = draft.value.trim()
  if (!text) return
  items.value.push({
    id: nextId++,
    text,
    status: 'todo',
    priority: 'none',
    important: false,
    quadrant: 'later',
    tags: [],
    recurrence: 'none',
    subtasks: [],
    groupId: typeof filters.value.listId === 'number' ? filters.value.listId : undefined,
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
  })
  draft.value = ''
}
function onAddKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter') addItem()
}
function removeItem(id: number) {
  items.value = items.value.filter(i => i.id !== id)
  pruneEmptyGroups()
}

function toggleGroup(id: number) {
  const group = groups.value.find(candidate => candidate.id === id)
  if (group) group.collapsed = !group.collapsed
}

function switchToActiveAndAdd() {
  tab.value = 'active'
  nextTick(() => addInputRef.value?.focus())
}
function cycleStatus(id: number) {
  const item = items.value.find(i => i.id === id)
  if (!item) return
  const previousStatus = item.status
  item.status = previousStatus === 'todo' ? 'doing' : previousStatus === 'doing' ? 'done' : 'todo'
  item.updatedAt = new Date().toISOString()
  if (previousStatus !== 'done' && item.status === 'done') scheduleNextRecurrence(item)
}
function moveItemByKeyboard(id: number, direction: -1 | 1) {
  const item = items.value.find(candidate => candidate.id === id)
  if (!item) return
  const visibleSiblingIndexes = items.value
    .map((candidate, index) => ({ candidate, index }))
    .filter(({ candidate }) => (
      candidate.groupId === item.groupId
      && (tab.value === 'done' ? candidate.status === 'done' : candidate.status !== 'done')
    ))
    .map(({ index }) => index)
  const position = visibleSiblingIndexes.findIndex(index => items.value[index].id === id)
  const targetPosition = position + direction
  if (position < 0 || targetPosition < 0 || targetPosition >= visibleSiblingIndexes.length) return
  const sourceIndex = visibleSiblingIndexes[position]
  const targetIndex = visibleSiblingIndexes[targetPosition]
  ;[items.value[sourceIndex], items.value[targetIndex]] = [items.value[targetIndex], items.value[sourceIndex]]
}
function onStatusKeydown(e: KeyboardEvent, id: number) {
  if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); cycleStatus(id) }
}
function startEdit(id: number) {
  const item = items.value.find(i => i.id === id)
  if (!item) return
  editingId.value = id
  editDraft.value = item.text
}
function saveEdit(id: number) {
  const item = items.value.find(i => i.id === id)
  if (!item) return
  const text = editDraft.value.trim()
  if (text) item.text = text
  editingId.value = null
}
function onEditKeydown(e: KeyboardEvent, id: number) {
  if (e.key === 'Enter') saveEdit(id)
  if (e.key === 'Escape') editingId.value = null
}

function scheduleNextRecurrence(item: TodoItem) {
  const dueAt = advanceDueAt(item.dueAt, item.recurrence)
  if (!dueAt) return
  const next: TodoItem = {
    ...item,
    id: nextId++,
    text: item.text,
    status: 'todo',
    dueAt,
    subtasks: item.subtasks.map(subtask => ({ ...subtask, done: false })),
    createdAt: new Date().toISOString(),
    updatedAt: new Date().toISOString(),
  }
  item.recurrence = 'none'
  items.value.push(next)
}

function openTaskDetail(item: TodoItem) {
  endItemDrag()
  detailDraft.value = {
    id: item.id,
    text: item.text,
    priority: item.priority,
    important: isImportant(item),
    quadrant: item.quadrant,
    dueAtLocal: toDateTimeLocal(item.dueAt),
    recurrence: item.recurrence,
    tagsText: item.tags.join('，'),
    groupId: item.groupId ?? 'none',
    notes: item.notes ?? '',
    subtasks: item.subtasks.map(subtask => ({ ...subtask })),
  }
  newSubtask.value = ''
}

function closeTaskDetail() {
  detailDraft.value = null
  newSubtask.value = ''
}

function saveTaskDetail() {
  const draftValue = detailDraft.value
  if (!draftValue) return
  const item = items.value.find(candidate => candidate.id === draftValue.id)
  if (!item) {
    closeTaskDetail()
    return
  }
  const text = draftValue.text.trim()
  if (!text) return
  item.text = text
  item.priority = draftValue.priority
  item.important = draftValue.important
  item.quadrant = draftValue.quadrant
  item.dueAt = fromDateTimeLocal(draftValue.dueAtLocal)
  item.recurrence = item.dueAt ? draftValue.recurrence : 'none'
  item.tags = [...new Set(
    draftValue.tagsText
      .split(/[,，\n#]+/)
      .map(tag => tag.trim())
      .filter(Boolean),
  )].slice(0, 20)
  item.groupId = draftValue.groupId === 'none' ? undefined : draftValue.groupId
  item.notes = draftValue.notes.trim() || undefined
  item.subtasks = draftValue.subtasks
    .map(subtask => ({ ...subtask, text: subtask.text.trim() }))
    .filter(subtask => subtask.text)
  item.updatedAt = new Date().toISOString()
  closeTaskDetail()
}

function addDetailSubtask() {
  const detail = detailDraft.value
  const text = newSubtask.value.trim()
  if (!detail || !text) return
  const nextSubtaskId = detail.subtasks.reduce((max, subtask) => Math.max(max, subtask.id), 0) + 1
  detail.subtasks.push({ id: nextSubtaskId, text, done: false })
  newSubtask.value = ''
}

function removeDetailSubtask(id: number) {
  if (!detailDraft.value) return
  detailDraft.value.subtasks = detailDraft.value.subtasks.filter(subtask => subtask.id !== id)
}

function resetFilters() {
  filters.value = { date: 'all', priority: 'all', listId: 'all', tag: '' }
}

function taskSubtaskLabel(item: TodoItem): string {
  if (item.subtasks.length === 0) return ''
  const done = item.subtasks.filter(subtask => subtask.done).length
  return `${done}/${item.subtasks.length}`
}

function isOverdueTask(item: TodoItem): boolean {
  return !!item.dueAt && new Date(item.dueAt).getTime() < Date.now()
}

function priorityClass(item: TodoItem): string {
  return `priority-${item.priority}`
}

function startGroupEdit(group: TodoGroup) {
  editingGroupId.value = group.id
  groupTitleDraft.value = group.title
  nextTick(() => {
    const input = rootRef.value?.querySelector<HTMLInputElement>(`[data-group-title-input="${group.id}"]`)
    input?.focus()
    input?.select()
  })
}

function saveGroupTitle(group: TodoGroup) {
  const title = groupTitleDraft.value.trim()
  if (title) group.title = title
  editingGroupId.value = null
}

function onGroupTitleKeydown(event: KeyboardEvent, group: TodoGroup) {
  if (event.key === 'Enter') saveGroupTitle(group)
  if (event.key === 'Escape') editingGroupId.value = null
}

function pruneEmptyGroups() {
  const usedGroupIds = new Set(
    items.value
      .map(item => item.groupId)
      .filter((id): id is number => id != null),
  )
  groups.value = groups.value.filter(group => usedGroupIds.has(group.id))
}

function leaveGroup(item: TodoItem) {
  if (item.groupId == null) return
  item.groupId = undefined
  pruneEmptyGroups()
}

// Drag
const draggingId = ref<number | null>(null)
const dragOverId = ref<number | null>(null)
const dragOverGroupId = ref<number | null>(null)
const draggingItem = computed(() => items.value.find(item => item.id === draggingId.value) || null)
const canUngroupDragged = computed(() => draggingItem.value?.groupId != null)
let pointerDrag: {
  id: number
  startX: number
  startY: number
  active: boolean
  previousUserSelect: string
  previousCursor: string
} | null = null

function beginItemDrag(item: TodoItem, event: PointerEvent) {
  if (!beginDragSession(item, event)) return
  window.addEventListener('pointermove', onItemPointerMove, { passive: false })
  window.addEventListener('pointerup', finishItemPointerDrag, { once: true })
  window.addEventListener('pointercancel', cancelItemPointerDrag, { once: true })
}

function beginItemMouseDrag(item: TodoItem, event: MouseEvent) {
  if (!beginDragSession(item, event)) return
  window.addEventListener('mousemove', onItemMouseMove, { passive: false })
  window.addEventListener('mouseup', finishItemPointerDrag, { once: true })
}

function beginDragSession(item: TodoItem, event: MouseEvent | PointerEvent): boolean {
  if (pointerDrag) return false
  if (event.button !== 0) return false
  if ('pointerType' in event && event.pointerType === 'touch') return false
  if ((event.target as HTMLElement).closest('button, input')) return false

  hideTodoTextTooltip()
  pointerDrag = {
    id: item.id,
    startX: event.clientX,
    startY: event.clientY,
    active: false,
    previousUserSelect: document.body.style.userSelect,
    previousCursor: document.body.style.cursor,
  }
  return true
}

function onItemPointerMove(event: PointerEvent) {
  handleItemDragMove(event)
}

function onItemMouseMove(event: MouseEvent) {
  handleItemDragMove(event)
}

function handleItemDragMove(event: MouseEvent | PointerEvent) {
  if (!pointerDrag) return
  if (!pointerDrag.active) {
    const distance = Math.hypot(
      event.clientX - pointerDrag.startX,
      event.clientY - pointerDrag.startY,
    )
    if (distance < 6) return
    pointerDrag.active = true
    draggingId.value = pointerDrag.id
    document.body.style.userSelect = 'none'
    document.body.style.cursor = 'grabbing'
  }

  event.preventDefault()
  const element = document.elementFromPoint(event.clientX, event.clientY)
  const groupHeader = element?.closest<HTMLElement>('[data-todo-group-id]')
  const groupId = Number(groupHeader?.dataset.todoGroupId)
  if (Number.isInteger(groupId)) {
    dragOverGroupId.value = groupId === draggingItem.value?.groupId ? null : groupId
    dragOverId.value = null
    return
  }
  dragOverGroupId.value = null
  const row = element?.closest<HTMLElement>('[data-todo-id]')
  const id = Number(row?.dataset.todoId)
  dragOverId.value = Number.isInteger(id) && id !== pointerDrag.id ? id : null
}

function finishItemPointerDrag(event: MouseEvent | PointerEvent) {
  if (pointerDrag?.active) {
    const element = document.elementFromPoint(event.clientX, event.clientY)
    if (element?.closest('[data-todo-ungroup]')) {
      dropOutsideGroup()
    } else {
      const groupHeader = element?.closest<HTMLElement>('[data-todo-group-id]')
      if (groupHeader) {
        const group = groups.value.find(candidate => candidate.id === Number(groupHeader.dataset.todoGroupId))
        if (group) dropIntoGroup(group)
      }
      const row = element?.closest<HTMLElement>('[data-todo-id]')
      const target = items.value.find(item => item.id === Number(row?.dataset.todoId))
      if (target) dropOnItem(target)
    }
  }
  endItemDrag()
}

function cancelItemPointerDrag() {
  endItemDrag()
}

function cleanupPointerDrag() {
  window.removeEventListener('pointermove', onItemPointerMove)
  window.removeEventListener('pointerup', finishItemPointerDrag)
  window.removeEventListener('pointercancel', cancelItemPointerDrag)
  window.removeEventListener('mousemove', onItemMouseMove)
  window.removeEventListener('mouseup', finishItemPointerDrag)
  if (pointerDrag) {
    document.body.style.userSelect = pointerDrag.previousUserSelect
    document.body.style.cursor = pointerDrag.previousCursor
  }
  pointerDrag = null
}

function endItemDrag() {
  draggingId.value = null
  dragOverId.value = null
  dragOverGroupId.value = null
  cleanupPointerDrag()
}

async function dropOnItem(target: TodoItem) {
  const dragged = draggingItem.value
  if (!dragged || dragged.id === target.id) return
  if (target.groupId != null) {
    if (target.groupId === dragged.groupId) return
    dragged.groupId = target.groupId
    const group = groups.value.find(candidate => candidate.id === target.groupId)
    if (group) group.collapsed = false
  } else {
    const group: TodoGroup = {
      id: nextGroupId++,
      title: `分组 ${nextGroupId - 1}`,
      collapsed: false,
    }
    groups.value.push(group)
    target.groupId = group.id
    dragged.groupId = group.id
  }
  pruneEmptyGroups()
  dragOverId.value = null
  draggingId.value = null
}

function dropOutsideGroup() {
  const dragged = draggingItem.value
  if (dragged?.groupId != null) dragged.groupId = undefined
  pruneEmptyGroups()
  endItemDrag()
}

function dropIntoGroup(group: TodoGroup) {
  const dragged = draggingItem.value
  if (!dragged || dragged.groupId === group.id) return
  dragged.groupId = group.id
  group.collapsed = false
  pruneEmptyGroups()
  dragOverGroupId.value = null
  draggingId.value = null
}

function clearDragOver(id: number) {
  if (dragOverId.value === id) dragOverId.value = null
}

function setDragOver(id: number) {
  if (draggingId.value != null && draggingId.value !== id) dragOverId.value = id
}

function setGroupDragOver(id: number) {
  if (draggingId.value != null && draggingItem.value?.groupId !== id) {
    dragOverGroupId.value = id
    dragOverId.value = null
  }
}

function clearGroupDragOver(id: number) {
  if (dragOverGroupId.value === id) dragOverGroupId.value = null
}

watch(tab, endItemDrag)

onUnmounted(endItemDrag)
onUnmounted(hideTodoTextTooltip)

const posKey = `todo-pos${props.widgetId != null ? '-' + props.widgetId : ''}`
const { x, y, onDragStart } = useWidgetDrag(props, posKey, 340, 140)

type ResizeAxis = 'width' | 'height' | 'both'
const sizeKey = `todo-size${props.widgetId != null ? '-' + props.widgetId : ''}`
const MIN_WIDTH = 220
const MIN_HEIGHT = 220
const MAX_WIDTH = 760
const MAX_HEIGHT = 780
const RESIZE_STEP = 8

function readCardSize() {
  try {
    const saved = JSON.parse(getItem(sizeKey) || 'null')
    return {
      width: Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, Number(saved?.width) || 300)),
      height: Math.max(MIN_HEIGHT, Math.min(MAX_HEIGHT, Number(saved?.height) || 380)),
    }
  } catch {
    return { width: 300, height: 380 }
  }
}

const cardSize = ref(readCardSize())
const viewportWidth = ref(window.innerWidth)
const viewportHeight = ref(window.innerHeight)
const resizeAxis = ref<ResizeAxis | null>(null)
const displayWidth = computed(() => Math.min(cardSize.value.width, viewportWidth.value - 16))
const displayHeight = computed(() => Math.min(cardSize.value.height, viewportHeight.value - 16))
const displayX = computed(() => {
  const maxX = Math.max(8, viewportWidth.value - displayWidth.value - 8)
  return Math.min(Math.max(8, x.value), maxX)
})
const displayY = computed(() => {
  const maxY = Math.max(8, viewportHeight.value - displayHeight.value - 8)
  return Math.min(Math.max(8, y.value), maxY)
})

watch(cardSize, value => {
  setItem(sizeKey, JSON.stringify(value))
}, { deep: true })

let resizeState: {
  axis: ResizeAxis
  startX: number
  startY: number
  width: number
  height: number
} | null = null

function clampSize(width: number, height: number) {
  return {
    width: Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, Math.round(width / RESIZE_STEP) * RESIZE_STEP)),
    height: Math.max(MIN_HEIGHT, Math.min(MAX_HEIGHT, Math.round(height / RESIZE_STEP) * RESIZE_STEP)),
  }
}

function beginResize(event: PointerEvent, axis: ResizeAxis) {
  event.preventDefault()
  event.stopPropagation()
  resizeState = {
    axis,
    startX: event.clientX,
    startY: event.clientY,
    width: cardSize.value.width,
    height: cardSize.value.height,
  }
  resizeAxis.value = axis
  window.addEventListener('pointermove', onResizeMove, { passive: false })
  window.addEventListener('pointerup', stopResize, { once: true })
  window.addEventListener('pointercancel', stopResize, { once: true })
}

function onResizeMove(event: PointerEvent) {
  if (!resizeState) return
  event.preventDefault()
  const width = resizeState.axis === 'height'
    ? resizeState.width
    : resizeState.width + event.clientX - resizeState.startX
  const height = resizeState.axis === 'width'
    ? resizeState.height
    : resizeState.height + event.clientY - resizeState.startY
  cardSize.value = clampSize(width, height)
}

function stopResize() {
  resizeState = null
  resizeAxis.value = null
  window.removeEventListener('pointermove', onResizeMove)
  window.removeEventListener('pointerup', stopResize)
  window.removeEventListener('pointercancel', stopResize)
}

function nudgeResize(event: KeyboardEvent, axis: ResizeAxis) {
  const widthStep = event.key === 'ArrowLeft' ? -RESIZE_STEP : event.key === 'ArrowRight' ? RESIZE_STEP : 0
  const heightStep = event.key === 'ArrowUp' ? -RESIZE_STEP : event.key === 'ArrowDown' ? RESIZE_STEP : 0
  const widthAllowed = axis !== 'height' && widthStep !== 0
  const heightAllowed = axis !== 'width' && heightStep !== 0
  if (!widthAllowed && !heightAllowed) return
  event.preventDefault()
  event.stopPropagation()
  cardSize.value = clampSize(
    cardSize.value.width + (widthAllowed ? widthStep : 0),
    cardSize.value.height + (heightAllowed ? heightStep : 0),
  )
}

function beginWidgetDrag(event: MouseEvent) {
  if (x.value !== displayX.value) x.value = displayX.value
  if (y.value !== displayY.value) y.value = displayY.value
  onDragStart(event)
}

function updateViewport() {
  viewportWidth.value = window.innerWidth
  viewportHeight.value = window.innerHeight
}

async function reloadExternalTodoData() {
  if (storageMode.value !== 'cloud' || !getCloudToken()) return
  await refreshCloudStorage()
  let nextItems: TodoItem[] = []
  let nextGroups: TodoGroup[] = []
  try {
    const parsedItems = JSON.parse(getItem(itemsKey) || '[]')
    if (Array.isArray(parsedItems)) {
      nextItems = parsedItems.flatMap((item, index) => {
        const normalized = normalizeTodoItem(item, index + 1)
        return normalized ? [normalized] : []
      })
    }
  } catch { /* Keep the current list when the cloud payload is malformed. */ }
  try {
    const parsedGroups = JSON.parse(getItem(groupsKey) || '[]')
    if (Array.isArray(parsedGroups)) {
      nextGroups = parsedGroups.flatMap((group) => {
        const normalized = normalizeTodoGroup(group)
        return normalized ? [normalized] : []
      })
    }
  } catch { /* Keep the current lists when the cloud payload is malformed. */ }

  applyingExternalData = true
  items.value = nextItems
  groups.value = nextGroups
  nextId = items.value.reduce((max, item) => Math.max(max, item.id), 0) + 1
  nextGroupId = groups.value.reduce((max, group) => Math.max(max, group.id), 0) + 1
  applyingExternalData = false
  await nextTick()
}

let stopTodoRealtime: (() => void) | null = null

onMounted(() => {
  window.addEventListener('resize', updateViewport)
  if (storageMode.value === 'cloud' && getCloudToken() && props.widgetId != null) {
    stopTodoRealtime = subscribeRealtime('todo.changed', (data) => {
      if (!data || typeof data !== 'object') return
      const widgetId = Number((data as { widgetId?: unknown }).widgetId)
      if (widgetId !== props.widgetId) return
      void reloadExternalTodoData().catch((reason) => {
        console.warn('待办云端同步失败', reason)
      })
    })
  }
})
onUnmounted(() => {
  stopResize()
  window.removeEventListener('resize', updateViewport)
  stopTodoRealtime?.()
  stopTodoRealtime = null
})
</script>

<template>
  <div
    ref="rootRef"
    class="todo-pad widget-card"
    :class="{ 'is-resizing': resizeAxis != null }"
    :style="{
      left: displayX + 'px',
      top: displayY + 'px',
      width: displayWidth + 'px',
      height: displayHeight + 'px',
    }"
  >
    <!-- Header: title + progress badge -->
    <DragBar
      variant="header"
      :on-drag-start="beginWidgetDrag"
      v-model:title="title"
      :editable="true"
      title-placeholder="✅ 待办"
    >
      <div class="todo-tabs" title="切换视图">
        <button class="todo-tab" :class="{ active: tab === 'active' }" @click="tab = 'active'">
          待办<span class="tab-count">{{ activeCount }}</span>
        </button>
        <button class="todo-tab" :class="{ active: tab === 'done' }" @click="tab = 'done'">
          已完成<span class="tab-count">{{ doneCount }}</span>
        </button>
      </div>
    </DragBar>

    <div class="todo-toolbar">
      <div class="todo-view-switch" aria-label="任务视图">
        <button
          type="button"
          :class="{ active: viewMode === 'list' }"
          title="列表视图"
          @click="viewMode = 'list'"
        >☷</button>
        <button
          type="button"
          :class="{ active: viewMode === 'timeline' }"
          title="时间线视图"
          @click="viewMode = 'timeline'"
        >⌁</button>
        <button
          type="button"
          :class="{ active: viewMode === 'quadrants' }"
          title="四象限视图"
          @click="viewMode = 'quadrants'"
        >▦</button>
      </div>
      <label v-if="viewMode === 'quadrants'" class="todo-quadrant-group-select">
        <span>分组</span>
        <select v-model="quadrantListId" aria-label="选择四象限待办分组">
          <option value="all">全部</option>
          <option v-for="group in groups" :key="group.id" :value="group.id">{{ group.title }}</option>
        </select>
      </label>
      <button
        type="button"
        class="todo-filter-trigger"
        :class="{ active: showFilters || hasActiveFilters }"
        @click="showFilters = !showFilters"
      >
        筛选<span v-if="hasActiveFilters"> · 已启用</span>
      </button>
    </div>

    <div v-if="showFilters" class="todo-filter-panel">
      <label>
        <span>日期</span>
        <select v-model="filters.date">
          <option value="all">全部</option>
          <option value="overdue">已逾期</option>
          <option value="today">今天</option>
          <option value="week">本周</option>
          <option value="no-date">未排期</option>
        </select>
      </label>
      <label>
        <span>优先级</span>
        <select v-model="filters.priority">
          <option value="all">全部</option>
          <option value="high">高</option>
          <option value="medium">中</option>
          <option value="low">低</option>
          <option value="none">无</option>
        </select>
      </label>
      <label>
        <span>清单</span>
        <select v-model="filters.listId">
          <option value="all">全部</option>
          <option v-for="group in groups" :key="group.id" :value="group.id">{{ group.title }}</option>
        </select>
      </label>
      <label>
        <span>标签</span>
        <select v-model="filters.tag">
          <option value="">全部</option>
          <option v-for="tag in availableTags" :key="tag" :value="tag">{{ tag }}</option>
        </select>
      </label>
      <button type="button" class="todo-filter-reset" @click="resetFilters">重置</button>
    </div>

    <!-- List -->
    <div v-if="viewMode === 'list'" class="todo-list">
      <div v-if="draggingItem" class="todo-drag-tip">
        拖到另一条任务上创建清单
      </div>
      <template v-for="entry in visibleEntries" :key="entry.kind === 'group' ? `group-${entry.group.id}` : `task-${entry.item.id}`">
        <div
          v-if="entry.kind === 'group'"
          class="todo-group-header"
          :class="{ 'drop-target': dragOverGroupId === entry.group.id }"
          :data-todo-group-id="entry.group.id"
          @pointerenter="setGroupDragOver(entry.group.id)"
          @pointerleave="clearGroupDragOver(entry.group.id)"
        >
          <button
            type="button"
            class="todo-group-toggle"
            :aria-expanded="!entry.group.collapsed"
            :aria-label="entry.group.collapsed ? '展开分组' : '收起分组'"
            @click="toggleGroup(entry.group.id)"
          >
            <svg viewBox="0 0 12 12" aria-hidden="true">
              <path d="m4 2.5 3.5 3.5L4 9.5" />
            </svg>
          </button>

          <input
            v-if="editingGroupId === entry.group.id"
            v-model="groupTitleDraft"
            class="todo-group-title-input"
            :data-group-title-input="entry.group.id"
            @blur="saveGroupTitle(entry.group)"
            @keydown="onGroupTitleKeydown($event, entry.group)"
          />
          <span
            v-else
            class="todo-group-title"
            title="双击编辑清单标题"
            @dblclick="startGroupEdit(entry.group)"
          >{{ entry.group.title }}</span>

          <span class="todo-group-count">{{ entry.count }}</span>
          <button
            class="todo-act todo-edit"
            title="编辑清单标题"
            @click="startGroupEdit(entry.group)"
          >✎</button>
        </div>

        <div
          v-else
          class="todo-item"
          :class="[
            entry.item.status,
            {
              'is-child': entry.groupId != null,
              'is-dragging': draggingId === entry.item.id,
              'drop-target': dragOverId === entry.item.id && draggingId !== entry.item.id,
              'is-important': isImportant(entry.item),
            },
            priorityClass(entry.item),
          ]"
          :data-todo-id="entry.item.id"
          @pointerdown="beginItemDrag(entry.item, $event)"
          @mousedown="beginItemMouseDrag(entry.item, $event)"
          @pointerenter="setDragOver(entry.item.id)"
          @pointerleave="clearDragOver(entry.item.id)"
          @mouseenter="showTodoTextTooltip($event, entry.item.text)"
          @mouseleave="hideTodoTextTooltip"
        >
          <button
            class="todo-status"
            :class="entry.item.status"
            :title="statusLabel[entry.item.status]"
            :aria-label="`状态：${statusLabel[entry.item.status]}，点击切换`"
            @click="cycleStatus(entry.item.id)"
            @keydown="onStatusKeydown($event, entry.item.id)"
          >
            <span v-if="entry.item.status === 'done'" class="todo-check">✓</span>
            <span v-else-if="entry.item.status === 'doing'" class="todo-dot"></span>
          </button>

          <input
            v-if="editingId === entry.item.id"
            v-model="editDraft"
            class="todo-edit-input"
            @blur="saveEdit(entry.item.id)"
            @keydown="onEditKeydown($event, entry.item.id)"
          />
          <div v-else class="todo-title-area">
            <span
              class="todo-text"
              tabindex="0"
              :aria-label="`${entry.item.text}。双击编辑，Alt 加上下方向键移动`"
              @focus="showTodoTextTooltip($event, entry.item.text)"
              @blur="hideTodoTextTooltip"
              @click="showTodoTextTooltip($event, entry.item.text)"
              @keydown.alt.up.prevent="moveItemByKeyboard(entry.item.id, -1)"
              @keydown.alt.down.prevent="moveItemByKeyboard(entry.item.id, 1)"
              @keydown.escape="hideTodoTextTooltip"
              @dblclick="startEdit(entry.item.id)"
            >{{ entry.item.text }}</span>
            <div
              v-if="entry.item.dueAt || entry.item.priority !== 'none' || entry.item.tags.length || entry.item.subtasks.length || entry.item.recurrence !== 'none'"
              class="todo-meta"
            >
              <span
                v-if="entry.item.dueAt"
                class="todo-chip todo-due-chip"
                :class="{ overdue: isOverdueTask(entry.item) }"
              >{{ formatDueAt(entry.item.dueAt) }}</span>
              <span
                v-if="entry.item.priority !== 'none'"
                class="todo-chip todo-priority-chip"
                :class="priorityClass(entry.item)"
              >{{ PRIORITY_LABEL[entry.item.priority] }}</span>
              <span v-if="entry.item.recurrence !== 'none'" class="todo-chip">↻ {{ RECURRENCE_LABEL[entry.item.recurrence] }}</span>
              <span v-if="entry.item.subtasks.length" class="todo-chip">☑ {{ taskSubtaskLabel(entry.item) }}</span>
              <span v-for="tag in entry.item.tags.slice(0, 2)" :key="tag" class="todo-chip todo-tag-chip">#{{ tag }}</span>
              <span v-if="entry.item.tags.length > 2" class="todo-chip">+{{ entry.item.tags.length - 2 }}</span>
            </div>
          </div>

          <button
            v-if="entry.groupId != null"
            class="todo-act todo-leave"
            title="移出清单"
            @click="leaveGroup(entry.item)"
          >↗</button>
          <button class="todo-act todo-detail" title="任务详情" @click="openTaskDetail(entry.item)">⋯</button>
          <button class="todo-act todo-edit" title="编辑" @click="startEdit(entry.item.id)">✎</button>
          <button class="todo-act todo-del" title="删除" @click="removeItem(entry.item.id)">✕</button>
        </div>
      </template>

      <div
        v-if="draggingItem && canUngroupDragged"
        class="todo-ungroup-zone"
        data-todo-ungroup
      >拖到这里移出清单</div>

      <div v-if="visibleEntries.length === 0" class="todo-empty">
        {{ hasActiveFilters ? '没有符合筛选条件的任务' : tab === 'done' ? '还没有完成的待办' : '暂无待办，添加一条吧 ✍️' }}
      </div>
    </div>

    <!-- Timeline -->
    <div v-else-if="viewMode === 'timeline'" class="todo-list todo-timeline">
      <div v-if="timelineItems.length === 0" class="todo-empty">
        {{ hasActiveFilters ? '没有符合筛选条件的任务' : '暂无排期任务' }}
      </div>
      <div
        v-for="item in timelineItems"
        :key="`timeline-${item.id}`"
        class="todo-timeline-item"
        :class="[item.status, priorityClass(item)]"
        @click="openTaskDetail(item)"
      >
        <span class="todo-timeline-dot" :class="item.status"></span>
        <div class="todo-timeline-content">
          <div class="todo-timeline-top">
            <span class="todo-timeline-date">{{ formatDueAt(item.dueAt) }}</span>
            <span v-if="item.recurrence !== 'none'" class="todo-chip">↻ {{ RECURRENCE_LABEL[item.recurrence] }}</span>
          </div>
          <span class="todo-timeline-title">{{ item.text }}</span>
          <div v-if="item.priority !== 'none' || item.tags.length || item.subtasks.length" class="todo-meta">
            <span v-if="item.priority !== 'none'" class="todo-chip" :class="priorityClass(item)">{{ PRIORITY_LABEL[item.priority] }}</span>
            <span v-if="item.subtasks.length" class="todo-chip">☑ {{ taskSubtaskLabel(item) }}</span>
            <span v-for="tag in item.tags.slice(0, 2)" :key="tag" class="todo-chip todo-tag-chip">#{{ tag }}</span>
          </div>
        </div>
      </div>
    </div>

    <!-- Eisenhower matrix -->
    <div v-else class="todo-list todo-quadrants">
      <section
        v-for="quadrant in quadrantGroups"
        :key="quadrant.key"
        class="todo-quadrant"
        :class="[
          `quadrant-${quadrant.key}`,
          { 'is-drop-target': quadrantDragOver === quadrant.key },
        ]"
        :data-quadrant-key="quadrant.key"
        @dragenter.prevent="setQuadrantDragOver($event, quadrant.key)"
        @dragover.prevent="setQuadrantDragOver($event, quadrant.key)"
        @dragleave="clearQuadrantDragOver($event, quadrant.key)"
        @drop="dropItemOnQuadrant($event, quadrant.key)"
      >
        <header>
          <strong>{{ quadrant.title }}</strong>
          <div class="todo-widget-quadrant-actions">
            <span>{{ quadrant.items.length }}</span>
            <button
              type="button"
              class="todo-widget-quadrant-add-trigger"
              :aria-label="`在${quadrant.title}添加任务`"
              :title="`在${quadrant.title}添加任务`"
              @click="beginQuadrantAdd(quadrant.key)"
            >＋</button>
          </div>
        </header>
        <small>{{ quadrant.hint }}</small>
        <div class="todo-quadrant-list">
          <div
            v-for="item in quadrant.items"
            :key="item.id"
            class="todo-quadrant-task"
            :class="[
              item.status,
              priorityClass(item),
              { 'is-dragging': quadrantDraggingId === item.id },
            ]"
            draggable="true"
            title="拖动到其他象限即可重新分类"
            @dragstart="startQuadrantDrag($event, item)"
            @dragend="endQuadrantDrag"
          >
            <button
              type="button"
              class="todo-quadrant-dot"
              :class="item.status"
              :aria-label="item.status === 'done' ? '恢复为待办' : '标记为已完成'"
              :title="item.status === 'done' ? '恢复为待办' : '标记为已完成'"
              @click.stop="toggleDoneInQuadrant(item.id)"
            >
              <span v-if="item.status === 'done'">✓</span>
              <i v-else-if="item.status === 'doing'" />
            </button>
            <button
              type="button"
              class="todo-quadrant-task-body"
              @click="openTaskDetail(item)"
            >
              <strong>{{ item.text }}</strong>
              <small v-if="item.dueAt">{{ formatDueAt(item.dueAt) }}</small>
            </button>
          </div>
          <span v-if="quadrant.items.length === 0" class="todo-quadrant-empty">暂无</span>
        </div>
        <form
          v-if="openQuadrantAdd === quadrant.key"
          class="todo-widget-quadrant-add-form"
          @submit.prevent="addQuadrantItem(quadrant.key)"
        >
          <input
            v-model="quadrantDrafts[quadrant.key]"
            :data-widget-quadrant-add="`${props.widgetId}-${quadrant.key}`"
            maxlength="500"
            placeholder="添加任务，回车保存"
            @keydown.esc.prevent="cancelQuadrantAdd(quadrant.key)"
          />
          <button type="submit" aria-label="添加任务">＋</button>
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
          class="todo-widget-quadrant-add-row"
          @click="beginQuadrantAdd(quadrant.key)"
        >＋ 添加</button>
      </section>
    </div>

    <!-- Fixed add slot keeps both tabs at the same height -->
    <div class="todo-add-slot">
      <div v-if="tab === 'active'" class="todo-add-row">
        <button class="todo-add-btn" title="添加" @click="addItem">＋</button>
        <input
          ref="addInputRef"
          v-model="draft"
          class="todo-add-input"
          placeholder="添加待办..."
          @keydown="onAddKeydown"
        />
      </div>
      <button v-else type="button" class="todo-add-switch" @click="switchToActiveAndAdd">
        ＋ 到待办页添加
      </button>
    </div>

    <!-- Status legend -->
    <div class="todo-legend">
      <span>○ 待办</span>
      <span class="lg-doing">● 进行中</span>
      <span class="lg-done">✓ 完成</span>
    </div>

    <Transition name="todo-detail">
      <form v-if="detailDraft" class="todo-detail-panel" @submit.prevent="saveTaskDetail">
        <header class="todo-detail-header">
          <strong>任务详情</strong>
          <button type="button" title="关闭" @click="closeTaskDetail">✕</button>
        </header>
        <div class="todo-detail-body">
          <label class="todo-field todo-field-wide">
            <span>标题</span>
            <input v-model="detailDraft.text" required maxlength="500" />
          </label>

          <div class="todo-field-grid">
            <label class="todo-field">
              <span>优先级</span>
              <select v-model="detailDraft.priority">
                <option value="none">无</option>
                <option value="low">低</option>
                <option value="medium">中</option>
                <option value="high">高</option>
              </select>
            </label>
              <label class="todo-field">
                <span>四象限</span>
                <select v-model="detailDraft.quadrant">
                  <option value="do">重要且紧急</option>
                  <option value="plan">重要不紧急</option>
                  <option value="delegate">紧急不重要</option>
                  <option value="later">不重要不紧急</option>
                </select>
              </label>
            <label class="todo-field">
              <span>清单</span>
              <select v-model="detailDraft.groupId">
                <option value="none">未分类</option>
                <option v-for="group in groups" :key="group.id" :value="group.id">{{ group.title }}</option>
              </select>
            </label>
          </div>

          <label class="todo-field todo-field-wide">
            <span>截止时间</span>
            <input v-model="detailDraft.dueAtLocal" type="datetime-local" />
          </label>

          <label class="todo-check-line">
            <input v-model="detailDraft.important" type="checkbox" />
            <span>标记为重要任务</span>
          </label>

          <div class="todo-field todo-field-wide">
            <span>重复规则</span>
            <div class="todo-recurrence-presets">
              <button
                v-for="option in RECURRENCE_OPTIONS"
                :key="option.value"
                type="button"
                :class="{ active: detailDraft.recurrence === option.value }"
                @click="detailDraft.recurrence = option.value"
              >{{ option.label }}</button>
            </div>
            <small v-if="!detailDraft.dueAtLocal">设置截止时间后才能自动生成下一次任务。</small>
          </div>

          <label class="todo-field todo-field-wide">
            <span>标签</span>
            <input v-model="detailDraft.tagsText" placeholder="用逗号分隔，例如：工作，本周" />
          </label>

          <fieldset class="todo-subtasks">
            <legend>子任务 / 检查事项 <span>{{ detailSubtaskLabel }}</span></legend>
            <label v-for="subtask in detailDraft.subtasks" :key="subtask.id" class="todo-subtask-row">
              <input v-model="subtask.done" type="checkbox" />
              <input v-model="subtask.text" maxlength="300" />
              <button type="button" title="删除子任务" @click="removeDetailSubtask(subtask.id)">✕</button>
            </label>
            <div class="todo-subtask-add">
              <input v-model="newSubtask" placeholder="添加检查事项" @keydown.enter.prevent="addDetailSubtask" />
              <button type="button" @click="addDetailSubtask">添加</button>
            </div>
          </fieldset>

          <label class="todo-field todo-field-wide">
            <span>备注</span>
            <textarea v-model="detailDraft.notes" rows="3" maxlength="5000"></textarea>
          </label>
        </div>
        <footer class="todo-detail-footer">
          <button type="button" @click="closeTaskDetail">取消</button>
          <button type="submit" class="primary">保存</button>
        </footer>
      </form>
    </Transition>

    <div class="todo-resize-controls">
      <button
        type="button"
        class="todo-resize-handle todo-resize-right"
        :aria-label="`调整宽度，当前 ${displayWidth} 像素，使用左右方向键`"
        title="拖动调整宽度"
        @pointerdown="beginResize($event, 'width')"
        @keydown="nudgeResize($event, 'width')"
      />
      <button
        type="button"
        class="todo-resize-handle todo-resize-bottom"
        :aria-label="`调整高度，当前 ${displayHeight} 像素，使用上下方向键`"
        title="拖动调整高度"
        @pointerdown="beginResize($event, 'height')"
        @keydown="nudgeResize($event, 'height')"
      />
      <button
        type="button"
        class="todo-resize-handle todo-resize-corner"
        :aria-label="`调整宽高，当前 ${displayWidth} × ${displayHeight}，使用方向键`"
        title="拖动调整宽高"
        @pointerdown="beginResize($event, 'both')"
        @keydown="nudgeResize($event, 'both')"
      >
        <span aria-hidden="true" />
      </button>
    </div>
  </div>

  <Teleport to="body">
    <Transition name="todo-tooltip">
      <div
        v-if="todoTooltip?.visible"
        class="todo-text-tooltip"
        :class="{ 'is-above': todoTooltip.placement === 'above' }"
        :style="{ left: todoTooltip.left + 'px', top: todoTooltip.top + 'px' }"
        role="tooltip"
      >{{ todoTooltip.text }}</div>
    </Transition>
  </Teleport>
</template>

<style scoped>
/* 待办清单 — 白色清单纸卡（实体纸张：明暗主题下都保持浅色，不反转） */
.todo-pad {
  position: absolute;
  display: flex;
  flex-direction: column;
  border-radius: var(--radius-md);
  overflow: hidden;
  z-index: 56;
}
.todo-pad.is-resizing { user-select: none; }

.todo-resize-controls {
  position: absolute;
  z-index: 30;
  inset: 26px 0 0;
  pointer-events: none;
}
.todo-resize-handle {
  position: absolute;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-ink-3);
  pointer-events: auto;
  touch-action: none;
}
.todo-resize-handle::before {
  content: "";
  position: absolute;
  background: color-mix(in srgb, var(--color-primary) 56%, transparent);
  opacity: 0;
  transition: opacity 140ms ease;
}
.todo-resize-handle:hover::before,
.todo-resize-handle:focus-visible::before,
.is-resizing .todo-resize-handle::before { opacity: 1; }
.todo-resize-right {
  top: 0;
  right: 0;
  bottom: 8px;
  width: 7px;
  cursor: ew-resize;
}
.todo-resize-right::before {
  top: 12px;
  right: 2px;
  bottom: 12px;
  width: 1px;
}
.todo-resize-bottom {
  right: 8px;
  bottom: 0;
  left: 0;
  height: 7px;
  cursor: ns-resize;
}
.todo-resize-bottom::before {
  right: 12px;
  bottom: 2px;
  left: 12px;
  height: 1px;
}
.todo-resize-corner {
  right: 6px;
  bottom: 6px;
  width: 18px;
  height: 18px;
  display: flex;
  align-items: flex-end;
  justify-content: flex-end;
  border-radius: 6px;
  cursor: nwse-resize;
}
.todo-resize-corner span {
  width: 8px;
  height: 8px;
  border-right: 1.5px solid currentColor;
  border-bottom: 1.5px solid currentColor;
  opacity: 0;
  transition: opacity 140ms ease, color 140ms ease;
}
.todo-pad:hover .todo-resize-corner span { opacity: 0.28; }
.todo-resize-corner:hover span,
.todo-resize-corner:focus-visible span,
.is-resizing .todo-resize-corner span {
  color: var(--color-primary);
  opacity: 1;
}

/* Header tabs — 待办 / 已完成 分段切换 */
.todo-tabs {
  display: flex;
  gap: 2px;
  background: rgba(0, 0, 0, 0.05);
  border-radius: var(--radius-sm);
  padding: 2px;
}
.todo-tab {
  border: none;
  background: transparent;
  border-radius: 5px;
  padding: 1px 7px;
  font-size: 0.62rem;
  font-weight: 700;
  color: var(--color-ink-3);
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 3px;
  transition: all 0.15s;
  font-family: inherit;
  white-space: nowrap;
}
.todo-tab:hover { color: var(--color-ink); }
.todo-tab.active {
  background: var(--color-paper);
  color: var(--color-ink);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.12);
}
.todo-tab .tab-count {
  font-size: 0.55rem;
  color: var(--color-ink-3);
  min-width: 13px;
  text-align: center;
}
.todo-tab.active .tab-count { color: var(--color-primary); }

.todo-toolbar {
  min-height: 27px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 3px 8px 2px;
  border-bottom: 1px solid color-mix(in srgb, var(--color-line) 72%, transparent);
}
.todo-view-switch {
  display: inline-flex;
  padding: 2px;
  border-radius: 7px;
  background: rgba(0, 0, 0, 0.05);
}
.todo-view-switch button,
.todo-filter-trigger {
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font-family: inherit;
  transition: background 140ms ease, color 140ms ease;
}
.todo-view-switch button {
  width: 25px;
  height: 19px;
  padding: 0;
  font-size: 0.78rem;
  line-height: 1;
}
.todo-view-switch button:hover,
.todo-filter-trigger:hover {
  color: var(--color-ink);
}
.todo-view-switch button.active {
  background: var(--color-paper);
  color: var(--color-primary);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.12);
}
.todo-filter-trigger {
  padding: 3px 7px;
  font-size: 0.61rem;
  font-weight: 650;
}
.todo-filter-trigger.active {
  background: var(--color-primary-soft);
  color: var(--color-primary);
}
.todo-filter-panel {
  position: absolute;
  z-index: 32;
  top: 62px;
  right: 8px;
  left: 8px;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 7px;
  padding: 9px;
  border: 1px solid var(--color-border);
  border-radius: 9px;
  background: color-mix(in srgb, var(--color-surface) 97%, transparent);
  box-shadow: 0 12px 30px rgba(15, 23, 42, 0.16);
}
.todo-filter-panel label {
  min-width: 0;
  display: grid;
  gap: 2px;
}
.todo-filter-panel label span {
  color: var(--color-ink-3);
  font-size: 0.55rem;
}
.todo-filter-panel select,
.todo-field select,
.todo-field input,
.todo-field textarea,
.todo-subtask-row input,
.todo-subtask-add input {
  min-width: 0;
  border: 1px solid var(--color-border);
  border-radius: 6px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink);
  font-family: inherit;
}
.todo-filter-panel select {
  width: 100%;
  height: 25px;
  padding: 0 4px;
  font-size: 0.62rem;
}
.todo-filter-panel select:focus,
.todo-field select:focus,
.todo-field input:focus,
.todo-field textarea:focus,
.todo-subtask-row input:focus,
.todo-subtask-add input:focus {
  border-color: var(--color-primary);
  box-shadow: var(--focus-ring);
}
.todo-filter-reset {
  align-self: end;
  height: 25px;
  border: 0;
  border-radius: 6px;
  background: rgba(0, 0, 0, 0.045);
  color: var(--color-ink-2);
  cursor: pointer;
  font-family: inherit;
  font-size: 0.61rem;
}
.todo-filter-reset:hover { color: var(--color-primary); }

/* List — fixed viewport across both tabs */
.todo-list {
  position: relative;
  min-height: 0;
  flex: 1;
  overflow-y: auto;
  padding: 4px 8px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.todo-timeline,
.todo-quadrants {
  gap: 7px;
}
.todo-item {
  display: flex;
  align-items: center;
  gap: 6px;
  min-height: 26px;
  height: auto;
  padding: 4px;
  border-radius: 6px;
  transition: background 0.15s;
  flex-shrink: 0;
  cursor: grab;
  user-select: none;
}
.todo-item.is-important {
  box-shadow: inset 2px 0 0 color-mix(in srgb, var(--color-coral) 62%, transparent);
}
.todo-item:active { cursor: grabbing; }
.todo-item:hover { background: rgba(0, 0, 0, 0.035); }
.todo-item.is-child {
  position: relative;
  padding-left: 21px;
}
.todo-item.is-child::before {
  content: "";
  position: absolute;
  left: 9px;
  top: -3px;
  bottom: -3px;
  width: 1px;
  background: color-mix(in srgb, var(--color-border) 72%, transparent);
}
.todo-item.is-dragging { opacity: 0.35; }
.todo-item.drop-target {
  background: var(--color-primary-soft);
  box-shadow: inset 0 0 0 1px color-mix(in srgb, var(--color-primary) 42%, transparent);
}

.todo-group-header {
  height: 28px;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 4px;
  border-radius: 6px;
  background: color-mix(in srgb, var(--color-ink) 4%, transparent);
  flex-shrink: 0;
}
.todo-group-header:hover { background: color-mix(in srgb, var(--color-ink) 7%, transparent); }
.todo-group-header.drop-target {
  background: var(--color-primary-soft);
  box-shadow: inset 0 0 0 1px color-mix(in srgb, var(--color-primary) 42%, transparent);
}
.todo-group-title {
  min-width: 0;
  flex: 1;
  overflow: hidden;
  color: var(--color-ink);
  cursor: text;
  font-size: 0.71rem;
  font-weight: 720;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-group-title-input {
  min-width: 0;
  flex: 1;
  height: 21px;
  padding: 0 5px;
  border: 1px solid var(--color-primary);
  border-radius: 5px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink);
  font-family: inherit;
  font-size: 0.7rem;
}

.todo-group-toggle {
  width: 14px;
  height: 18px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  padding: 0;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
}
.todo-group-toggle:hover { color: var(--color-ink); background: rgba(0, 0, 0, 0.04); }
.todo-group-toggle svg {
  width: 11px;
  height: 11px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.6;
  stroke-linecap: round;
  stroke-linejoin: round;
  transition: transform 150ms ease;
}
.todo-group-toggle[aria-expanded="true"] svg { transform: rotate(90deg); }
.todo-group-count {
  min-width: 16px;
  padding: 1px 4px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--color-ink) 6%, transparent);
  color: var(--color-ink-3);
  font-size: 0.54rem;
  text-align: center;
  flex-shrink: 0;
}
.todo-drag-tip {
  position: absolute;
  z-index: 2;
  top: 3px;
  right: 10px;
  left: 10px;
  margin: 0;
  padding: 4px 7px;
  border-radius: 6px;
  background: color-mix(in srgb, var(--color-surface) 92%, transparent);
  color: var(--color-ink-2);
  box-shadow: 0 3px 10px rgba(15, 23, 42, 0.08);
  font-size: 0.59rem;
  text-align: center;
  pointer-events: none;
}
.todo-ungroup-zone {
  min-height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-top: 4px;
  border: 1px dashed color-mix(in srgb, var(--color-ink-3) 36%, transparent);
  border-radius: 6px;
  color: var(--color-ink-3);
  font-size: 0.6rem;
}
.todo-ungroup-zone:hover {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary);
}

/* Timeline */
.todo-timeline {
  position: relative;
  padding-left: 13px;
}
.todo-timeline::before {
  content: "";
  position: absolute;
  top: 8px;
  bottom: 8px;
  left: 16px;
  width: 1px;
  background: color-mix(in srgb, var(--color-primary) 28%, var(--color-border));
}
.todo-timeline-item {
  position: relative;
  display: flex;
  gap: 8px;
  min-height: 42px;
  padding: 5px 6px 5px 10px;
  border-radius: 8px;
  cursor: pointer;
}
.todo-timeline-item:hover { background: rgba(0, 0, 0, 0.035); }
.todo-timeline-dot {
  position: absolute;
  z-index: 1;
  top: 10px;
  left: -1px;
  width: 7px;
  height: 7px;
  border: 2px solid var(--color-paper);
  border-radius: 50%;
  background: var(--color-ink-3);
  box-shadow: 0 0 0 1px color-mix(in srgb, var(--color-ink-3) 45%, transparent);
}
.todo-timeline-dot.doing { background: var(--status-idle); }
.todo-timeline-dot.done { background: var(--color-primary); }
.todo-timeline-content {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.todo-timeline-top {
  display: flex;
  align-items: center;
  gap: 4px;
}
.todo-timeline-date {
  color: var(--color-primary);
  font-size: 0.56rem;
  font-weight: 750;
}
.todo-timeline-title {
  overflow: hidden;
  color: var(--color-ink);
  font-size: 0.7rem;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.todo-timeline-item.done .todo-timeline-title {
  color: var(--color-ink-3);
  text-decoration: line-through;
}

/* Eisenhower matrix */
.todo-quadrants {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  grid-template-rows: repeat(2, minmax(0, 1fr));
}
.todo-quadrant {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 6px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  background: color-mix(in srgb, var(--color-surface) 70%, transparent);
  overflow: hidden;
}
.todo-quadrant header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
}
.todo-quadrant header strong {
  color: var(--color-ink);
  font-size: 0.59rem;
}
.todo-quadrant header span {
  min-width: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: rgba(0, 0, 0, 0.055);
  color: var(--color-ink-3);
  font-size: 0.5rem;
  text-align: center;
}
.todo-widget-quadrant-actions {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
.todo-widget-quadrant-add-trigger {
  width: 18px;
  height: 18px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: rgba(0, 0, 0, 0.055);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 700 0.7rem/1 var(--font-family);
}
.todo-widget-quadrant-add-trigger:hover {
  background: var(--color-primary-soft);
  color: var(--color-primary);
}
.todo-quadrant > small {
  color: var(--color-ink-3);
  font-size: 0.49rem;
}
.quadrant-do { border-color: color-mix(in srgb, var(--color-danger) 30%, var(--color-border)); }
.quadrant-plan { border-color: color-mix(in srgb, #f59e0b 32%, var(--color-border)); }
.quadrant-delegate { border-color: color-mix(in srgb, var(--status-drink) 30%, var(--color-border)); }
.todo-quadrant-list {
  min-height: 0;
  flex: 1;
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.todo-quadrant-task {
  width: 100%;
  min-height: 26px;
  display: flex;
  align-items: flex-start;
  gap: 5px;
  padding: 4px;
  border: 0;
  border-radius: 5px;
  background: rgba(255, 255, 255, 0.46);
  color: var(--color-ink);
  cursor: grab;
  font-family: inherit;
  text-align: left;
}
.todo-quadrant-task:active { cursor: grabbing; }
.todo-quadrant-task:hover { background: var(--color-surface); }
.todo-quadrant-dot {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  display: grid;
  place-items: center;
  margin-top: 0;
  padding: 0;
  border: 1.3px solid var(--color-ink-3);
  border-radius: 50%;
  background: transparent;
  color: #fff;
  cursor: pointer;
  font: 700 0.56rem/1 var(--font-family);
}
.todo-quadrant-dot.doing {
  border-color: var(--status-idle);
  background: var(--status-idle);
}
.todo-quadrant-dot.done {
  border-color: var(--color-primary);
  background: var(--color-primary);
}
.todo-quadrant-dot i {
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: #fff;
}
.todo-quadrant-task-body {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-family: inherit;
  text-align: left;
}
.todo-quadrant-task strong {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  font-size: 0.59rem;
  font-weight: 650;
  line-height: 1.28;
  overflow-wrap: anywhere;
}
.todo-quadrant-task small {
  color: var(--color-ink-3);
  font-size: 0.48rem;
}
.todo-quadrant-task.done strong {
  color: var(--color-ink-3);
  text-decoration: line-through;
}
.todo-quadrant-empty {
  padding: 7px 0;
  color: var(--color-ink-3);
  font-size: 0.54rem;
  text-align: center;
}
.todo-widget-quadrant-add-row {
  min-height: 22px;
  flex: 0 0 auto;
  padding: 0 5px;
  border: 1px dashed var(--color-border);
  border-radius: 5px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font: 560 0.5rem var(--font-family);
  text-align: left;
}
.todo-widget-quadrant-add-row:hover {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary);
}
.todo-widget-quadrant-add-form {
  min-width: 0;
  flex: 0 0 auto;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 22px 22px;
  gap: 3px;
}
.todo-widget-quadrant-add-form input {
  min-width: 0;
  height: 22px;
  padding: 0 5px;
  border: 1px solid var(--color-border);
  border-radius: 5px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink);
  font: 0.55rem var(--font-family);
}
.todo-widget-quadrant-add-form input:focus {
  border-color: var(--color-primary);
  box-shadow: var(--focus-ring);
}
.todo-widget-quadrant-add-form button {
  height: 22px;
  padding: 0;
  border: 0;
  border-radius: 5px;
  background: var(--color-primary);
  color: #07372e;
  cursor: pointer;
  font-family: inherit;
}
.todo-widget-quadrant-add-form button.quiet {
  background: rgba(0, 0, 0, 0.055);
  color: var(--color-ink-3);
}

/* Task detail drawer */
.todo-detail-panel {
  position: absolute;
  z-index: 45;
  inset: 0;
  display: flex;
  flex-direction: column;
  background: color-mix(in srgb, var(--color-paper) 98%, var(--color-surface));
}
.todo-detail-header {
  min-height: 35px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 10px;
  border-bottom: 1px solid var(--color-line);
}
.todo-detail-header strong {
  font-size: 0.76rem;
}
.todo-detail-header button {
  width: 24px;
  height: 24px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font-family: inherit;
}
.todo-detail-header button:hover {
  background: rgba(0, 0, 0, 0.05);
  color: var(--color-ink);
}
.todo-detail-body {
  min-height: 0;
  flex: 1;
  overflow: auto;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 9px;
}
.todo-field-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}
.todo-field {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
  color: var(--color-ink-2);
  font-size: 0.59rem;
}
.todo-field > span {
  font-weight: 650;
}
.todo-field input,
.todo-field select {
  width: 100%;
  height: 29px;
  padding: 0 7px;
  font-size: 0.68rem;
}
.todo-field textarea {
  width: 100%;
  min-height: 56px;
  padding: 6px 7px;
  resize: vertical;
  font-size: 0.68rem;
  line-height: 1.45;
}
.todo-field small {
  color: var(--color-ink-3);
  font-size: 0.51rem;
  line-height: 1.35;
}
.todo-check-line {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--color-ink-2);
  font-size: 0.63rem;
  cursor: pointer;
}
.todo-check-line input {
  accent-color: var(--color-primary);
}
.todo-recurrence-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
.todo-recurrence-presets button {
  padding: 4px 7px;
  border: 1px solid var(--color-border);
  border-radius: 999px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font-family: inherit;
  font-size: 0.57rem;
}
.todo-recurrence-presets button:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}
.todo-recurrence-presets button.active {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 700;
}
.todo-subtasks {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 7px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
}
.todo-subtasks legend {
  padding: 0 4px;
  color: var(--color-ink-2);
  font-size: 0.61rem;
  font-weight: 650;
}
.todo-subtasks legend span {
  color: var(--color-primary);
  font-size: 0.52rem;
}
.todo-subtask-row,
.todo-subtask-add {
  display: flex;
  align-items: center;
  gap: 5px;
}
.todo-subtask-row input[type="checkbox"] {
  flex-shrink: 0;
  accent-color: var(--color-primary);
}
.todo-subtask-row input:not([type="checkbox"]),
.todo-subtask-add input {
  min-width: 0;
  flex: 1;
  height: 25px;
  padding: 0 6px;
  font-size: 0.62rem;
}
.todo-subtask-row button,
.todo-subtask-add button {
  height: 25px;
  padding: 0 6px;
  border: 0;
  border-radius: 5px;
  background: rgba(0, 0, 0, 0.045);
  color: var(--color-ink-3);
  cursor: pointer;
  font-family: inherit;
  font-size: 0.56rem;
}
.todo-subtask-row button:hover {
  background: color-mix(in srgb, var(--color-danger) 9%, transparent);
  color: var(--color-danger);
}
.todo-subtask-add button {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 650;
}
.todo-detail-footer {
  display: flex;
  justify-content: flex-end;
  gap: 7px;
  padding: 8px 10px;
  border-top: 1px solid var(--color-line);
}
.todo-detail-footer button {
  min-width: 58px;
  height: 28px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font-family: inherit;
  font-size: 0.65rem;
}
.todo-detail-footer button.primary {
  border-color: var(--color-primary);
  background: var(--color-primary);
  color: #fff;
  font-weight: 700;
}
.todo-detail-enter-active,
.todo-detail-leave-active {
  transition: opacity 150ms ease, transform 180ms ease;
}
.todo-detail-enter-from,
.todo-detail-leave-to {
  opacity: 0;
  transform: translateY(10px);
}

/* Status dot — 三态循环：○ 待办 → ● 进行中 → ✓ 已完成 */
.todo-status {
  position: relative;
  width: 24px; height: 24px;
  border-radius: 50%;
  border: 0;
  background: transparent;
  cursor: pointer;
  padding: 0;
  display: flex; align-items: center; justify-content: center;
  flex-shrink: 0;
  transition: all 0.18s;
  font-family: inherit;
}
.todo-status::before {
  content: "";
  width: 15px;
  height: 15px;
  border: 1.8px solid var(--color-ink-3);
  border-radius: 50%;
}
.todo-status.doing {
  background: color-mix(in srgb, var(--status-idle) 18%, transparent);
}
.todo-status.doing::before {
  border-color: var(--status-idle);
  background: var(--status-idle);
}
.todo-status.done {
  background: color-mix(in srgb, var(--color-primary) 15%, transparent);
}
.todo-status.done::before {
  border-color: var(--color-primary);
  background: var(--color-primary);
}
.todo-check {
  font-size: 9px; font-weight: 800;
  color: #fff; line-height: 1;
  position: absolute;
}
.todo-dot {
  width: 5px; height: 5px; border-radius: 50%;
  background: #fff;
  animation: todo-pulse 1.2s ease infinite;
  position: absolute;
}
@keyframes todo-pulse { 0%, 100% { opacity: 1; } 50% { opacity: 0.4; } }

/* Text */
.todo-text {
  min-width: 0;
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  font-size: 0.75rem;
  line-height: 1.35;
  color: var(--color-ink);
  overflow-wrap: anywhere;
  white-space: normal;
  cursor: pointer;
  user-select: none;
}
.todo-title-area {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.todo-meta {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 3px;
  overflow: hidden;
  white-space: nowrap;
}
.todo-chip {
  min-width: 0;
  max-width: 110px;
  overflow: hidden;
  padding: 1px 5px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--color-ink) 6%, transparent);
  color: var(--color-ink-3);
  font-size: 0.52rem;
  line-height: 1.45;
  text-overflow: ellipsis;
  flex-shrink: 0;
}
.todo-due-chip.overdue {
  background: color-mix(in srgb, var(--color-danger) 9%, transparent);
  color: var(--color-danger);
}
.todo-priority-chip.priority-high {
  background: color-mix(in srgb, var(--color-danger) 10%, transparent);
  color: var(--color-danger);
}
.todo-priority-chip.priority-medium {
  background: color-mix(in srgb, #f59e0b 13%, transparent);
  color: #b7791f;
}
.todo-priority-chip.priority-low {
  background: color-mix(in srgb, var(--status-drink) 12%, transparent);
  color: var(--status-drink-dark);
}
.todo-tag-chip {
  background: var(--color-primary-soft);
  color: color-mix(in srgb, var(--color-primary) 76%, var(--color-ink));
}
.todo-item.doing .todo-text {
  color: var(--color-ink);
  font-weight: 600;
}
.todo-item.done .todo-text {
  color: var(--color-ink-3);
  text-decoration: line-through;
}

.todo-text-tooltip {
  position: fixed;
  z-index: 5000;
  width: max-content;
  max-width: min(320px, calc(100vw - 24px));
  padding: 9px 11px;
  border: 1px solid color-mix(in srgb, var(--color-border) 78%, transparent);
  border-radius: 10px;
  background: color-mix(in srgb, var(--color-surface) 94%, transparent);
  backdrop-filter: blur(14px) saturate(1.2);
  -webkit-backdrop-filter: blur(14px) saturate(1.2);
  box-shadow: 0 14px 34px rgba(15, 23, 42, 0.18);
  color: var(--color-ink);
  font-size: 0.72rem;
  line-height: 1.55;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
  pointer-events: none;
}
.todo-text-tooltip.is-above { transform: translateY(-100%); }
.todo-tooltip-enter-active,
.todo-tooltip-leave-active { transition: opacity 120ms ease, transform 120ms ease; }
.todo-tooltip-enter-from,
.todo-tooltip-leave-to { opacity: 0; }
.todo-tooltip-enter-from:not(.is-above),
.todo-tooltip-leave-to:not(.is-above) { transform: translateY(-3px); }
.todo-tooltip-enter-from.is-above,
.todo-tooltip-leave-to.is-above { transform: translateY(calc(-100% + 3px)); }

/* Hover actions — 编辑 / 删除 */
.todo-act {
  width: 24px; height: 24px;
  border: none; border-radius: 4px;
  background: transparent;
  color: var(--color-ink-3);
  font-size: 10px;
  cursor: pointer;
  display: flex; align-items: center; justify-content: center;
  opacity: 0;
  padding: 0;
  flex-shrink: 0;
  transition: opacity 0.15s, background 0.15s, color 0.15s;
  font-family: inherit;
}
.todo-item:hover .todo-act,
.todo-group-header:hover .todo-act,
.todo-act:focus-visible { opacity: 1; }
@media (hover: none) {
  .todo-act { opacity: 0.72; }
  .todo-edit { display: none; }
}
.todo-edit:hover { background: var(--color-primary-soft); color: var(--color-primary); }
.todo-detail:hover { background: var(--color-primary-soft); color: var(--color-primary); }
.todo-leave:hover { background: var(--color-primary-soft); color: var(--color-primary); }
.todo-del:hover { background: color-mix(in srgb, var(--color-danger) 10%, transparent); color: var(--color-danger); }

/* Inline edit input */
.todo-edit-input {
  flex: 1;
  min-width: 0;
  height: 20px;
  border: 1.5px solid var(--color-primary);
  border-radius: 5px;
  padding: 0 4px;
  font-size: 0.75rem;
  outline: none;
  font-family: inherit;
  background: var(--color-surface);
  color: var(--color-ink);
}

/* Empty state */
.todo-empty {
  height: 52px;
  display: flex; align-items: center; justify-content: center;
  font-size: 0.72rem;
  color: var(--color-ink-3);
  user-select: none;
}

/* Add row — 紧凑 */
.todo-add-slot {
  height: 34px;
  flex-shrink: 0;
  border-top: 1px dashed var(--color-line);
}
.todo-add-row {
  height: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
}
.todo-add-switch {
  width: 100%;
  height: 100%;
  padding: 0 10px;
  border: 0;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font-family: inherit;
  font-size: 0.68rem;
  text-align: center;
}
.todo-add-switch:hover { color: var(--color-primary); }
.todo-add-btn {
  width: 16px; height: 16px;
  border: none; border-radius: 50%;
  background: var(--color-primary);
  color: #fff;
  font-size: 11px; line-height: 1;
  cursor: pointer;
  display: flex; align-items: center; justify-content: center;
  padding: 0;
  flex-shrink: 0;
  transition: background 0.2s, transform 0.2s;
  font-family: inherit;
}
.todo-add-btn:hover { background: var(--color-primary-hover); transform: scale(1.12); }
.todo-add-input {
  flex: 1;
  min-width: 0;
  border: none; outline: none;
  background: transparent;
  font-size: 0.75rem;
  color: var(--color-ink);
  font-family: inherit;
  padding: 2px 0;
}
.todo-add-input::placeholder { color: var(--color-ink-3); }

/* Status legend — 一行说明 */
.todo-legend {
  display: flex;
  justify-content: center;
  gap: 12px;
  padding: 4px 0 7px;
  border-top: 1px solid var(--color-line);
  font-size: 0.58rem;
  color: var(--color-ink-3);
  user-select: none;
}
.todo-legend .lg-doing { color: var(--status-idle); font-weight: 700; }
.todo-legend .lg-done { color: var(--color-primary); font-weight: 700; }

@media (max-width: 820px) {
  .todo-tab {
    min-height: 36px;
    padding: 0 9px;
    font-size: 0.72rem;
  }
  .todo-toolbar {
    min-height: 44px;
    padding: 3px 8px;
  }
  .todo-view-switch button {
    width: 38px;
    height: 36px;
    font-size: 1rem;
  }
  .todo-filter-trigger {
    min-height: 36px;
    padding: 0 10px;
    font-size: 0.7rem;
  }
  .todo-filter-panel {
    top: 74px;
    gap: 9px;
    padding: 11px;
  }
  .todo-filter-panel select {
    height: 40px;
    font-size: 16px;
  }
  .todo-filter-reset {
    min-height: 40px;
    font-size: 0.75rem;
  }
  .todo-item {
    min-height: 46px;
    padding: 5px 4px;
  }
  .todo-status {
    width: 44px;
    height: 44px;
  }
  .todo-status::before {
    width: 19px;
    height: 19px;
  }
  .todo-text { font-size: 0.95rem; }
  .todo-chip {
    max-width: 126px;
    font-size: 0.62rem;
  }
  .todo-act {
    position: relative;
    width: 30px;
    height: 36px;
    font-size: 0.78rem;
    opacity: 0.78;
  }
  .todo-act::after {
    content: "";
    position: absolute;
    inset: -4px;
  }
  .todo-edit { display: none; }
  .todo-group-header { min-height: 40px; }
  .todo-group-title { font-size: 0.84rem; }
  .todo-add-slot { height: 54px; }
  .todo-add-row { padding: 7px 10px; }
  .todo-add-btn {
    width: 36px;
    height: 36px;
    font-size: 1.15rem;
  }
  .todo-add-input {
    min-height: 40px;
    font-size: 17px;
  }
  .todo-add-switch { min-height: 48px; font-size: 0.82rem; }
  .todo-detail-header { min-height: 48px; }
  .todo-detail-header button { width: 40px; height: 40px; }
  .todo-field { font-size: 0.72rem; }
  .todo-field input,
  .todo-field select {
    min-height: 42px;
    font-size: 17px;
  }
  .todo-field textarea { font-size: 17px; }
  .todo-check-line { min-height: 44px; font-size: 0.8rem; }
  .todo-recurrence-presets button {
    min-height: 38px;
    padding: 0 10px;
    font-size: 0.72rem;
  }
  .todo-subtask-row input:not([type="checkbox"]),
  .todo-subtask-add input {
    min-height: 40px;
    font-size: 17px;
  }
  .todo-subtask-row button,
  .todo-subtask-add button { min-width: 40px; height: 40px; }
  .todo-detail-footer button { min-height: 42px; font-size: 0.76rem; }
  .todo-timeline-item { min-height: 50px; padding: 8px 6px 8px 10px; }
  .todo-timeline-title { font-size: 0.9rem; }
  .todo-quadrant-task { min-height: 42px; padding: 6px; }
  .todo-quadrant-dot {
    width: 26px;
    height: 26px;
    flex-basis: 26px;
    font-size: 0.72rem;
  }
  .todo-quadrant-task strong { font-size: 0.72rem; }
  .todo-widget-quadrant-add-trigger {
    width: 32px;
    height: 32px;
    font-size: 1rem;
  }
  .todo-widget-quadrant-add-row { min-height: 38px; font-size: 0.68rem; }
  .todo-widget-quadrant-add-form {
    grid-template-columns: minmax(0, 1fr) 38px 38px;
  }
  .todo-widget-quadrant-add-form input,
  .todo-widget-quadrant-add-form button {
    height: 38px;
    font-size: 16px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .todo-detail-enter-active,
  .todo-detail-leave-active,
  .todo-tooltip-enter-active,
  .todo-tooltip-leave-active,
  .todo-status,
  .todo-act {
    transition-duration: 0.01ms !important;
  }
}

.todo-quadrant-group-select {
  min-width: 0;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0 6px;
  border-radius: 7px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
  color: var(--color-ink-3);
  font-size: 0.58rem;
}
.todo-quadrant-group-select select {
  min-width: 0;
  max-width: 92px;
  height: 24px;
  padding: 0 2px;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--color-ink-2);
  font: inherit;
  font-size: 0.62rem;
}
.todo-quadrant.is-drop-target {
  background: color-mix(in srgb, var(--color-primary) 12%, var(--color-surface));
  box-shadow: inset 0 0 0 2px color-mix(in srgb, var(--color-primary) 58%, transparent);
}
.todo-quadrant-task[draggable="true"] {
  cursor: grab;
  touch-action: manipulation;
}
.todo-quadrant-task[draggable="true"]:active { cursor: grabbing; }
.todo-quadrant-task.is-dragging {
  opacity: 0.4;
  transform: scale(0.98);
}

@media (max-width: 680px) {
  .todo-quadrant-group-select {
    min-height: 36px;
    flex: 1;
  }
  .todo-quadrant-group-select select {
    max-width: none;
    height: 32px;
    font-size: 16px;
  }
}
</style>
