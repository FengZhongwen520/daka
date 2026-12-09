export type TodoStatus = 'todo' | 'doing' | 'done'
export type TodoPriority = 'none' | 'low' | 'medium' | 'high'
export type TodoRecurrence = 'none' | 'daily' | 'weekdays' | 'weekly' | 'monthly' | 'yearly'
export type TodoQuadrant = 'do' | 'plan' | 'delegate' | 'later'
export type TodoViewMode = 'list' | 'timeline' | 'quadrants'
export type TodoDateFilter = 'all' | 'overdue' | 'today' | 'week' | 'no-date'

export interface TodoSubtask {
  id: number
  text: string
  done: boolean
}

export interface TodoItem {
  id: number
  text: string
  status: TodoStatus
  groupId?: number
  priority: TodoPriority
  important: boolean
  quadrant: TodoQuadrant
  tags: string[]
  dueAt?: string
  recurrence: TodoRecurrence
  subtasks: TodoSubtask[]
  notes?: string
  createdAt?: string
  updatedAt?: string
}

export interface TodoGroup {
  id: number
  title: string
  collapsed: boolean
}

export interface TodoFilters {
  date: TodoDateFilter
  priority: TodoPriority | 'all'
  listId: number | 'all'
  tag: string
}

export const PRIORITY_LABEL: Record<TodoPriority, string> = {
  none: '无优先级',
  low: '低',
  medium: '中',
  high: '高',
}

export const RECURRENCE_LABEL: Record<TodoRecurrence, string> = {
  none: '不重复',
  daily: '每天',
  weekdays: '工作日',
  weekly: '每周',
  monthly: '每月',
  yearly: '每年',
}

export const RECURRENCE_OPTIONS = [
  { value: 'none', label: '不重复' },
  { value: 'daily', label: '每天' },
  { value: 'weekdays', label: '工作日' },
  { value: 'weekly', label: '每周' },
  { value: 'monthly', label: '每月' },
  { value: 'yearly', label: '每年' },
] satisfies Array<{ value: TodoRecurrence; label: string }>

function recordOf(value: unknown): Record<string, unknown> | null {
  return value != null && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : null
}

function finiteInteger(value: unknown): number | null {
  const number = Number(value)
  return Number.isInteger(number) ? number : null
}

function normalizePriority(value: unknown): TodoPriority {
  return value === 'low' || value === 'medium' || value === 'high' ? value : 'none'
}

function normalizeRecurrence(value: unknown): TodoRecurrence {
  return value === 'daily'
    || value === 'weekdays'
    || value === 'weekly'
    || value === 'monthly'
    || value === 'yearly'
    ? value
    : 'none'
}

function normalizeStatus(value: unknown): TodoStatus {
  return value === 'doing' || value === 'done' ? value : 'todo'
}

function normalizeQuadrant(value: unknown): TodoQuadrant {
  return value === 'do' || value === 'plan' || value === 'delegate' || value === 'later'
    ? value
    : 'later'
}

function normalizeSubtasks(value: unknown): TodoSubtask[] {
  if (!Array.isArray(value)) return []
  let fallbackId = 1
  return value.flatMap((candidate) => {
    const source = typeof candidate === 'string' ? { text: candidate } : recordOf(candidate)
    if (!source) return []
    const text = String(source.text ?? '').trim()
    if (!text) return []
    const id = finiteInteger(source.id) ?? fallbackId
    fallbackId = Math.max(fallbackId + 1, id + 1)
    return [{
      id,
      text,
      done: source.done === true || source.completed === true,
    }]
  })
}

export function normalizeTodoItem(value: unknown, fallbackId = 1): TodoItem | null {
  const source = recordOf(value)
  if (!source) return null
  const text = String(source.text ?? source.title ?? '').trim()
  if (!text) return null
  const id = finiteInteger(source.id) ?? fallbackId
  const priority = normalizePriority(source.priority)
  const tags = Array.isArray(source.tags)
    ? [...new Set(source.tags.map(tag => String(tag).trim()).filter(Boolean))].slice(0, 20)
    : []
  const dueAt = typeof source.dueAt === 'string' && source.dueAt.trim() ? source.dueAt : undefined
  return {
    id,
    text,
    status: normalizeStatus(source.status),
    groupId: finiteInteger(source.groupId) ?? undefined,
    priority,
    important: typeof source.important === 'boolean'
      ? source.important
      : priority === 'high' || priority === 'medium',
    quadrant: normalizeQuadrant(source.quadrant),
    tags,
    dueAt,
    recurrence: normalizeRecurrence(source.recurrence),
    subtasks: normalizeSubtasks(source.subtasks),
    notes: typeof source.notes === 'string' && source.notes.trim() ? source.notes : undefined,
    createdAt: typeof source.createdAt === 'string' ? source.createdAt : undefined,
    updatedAt: typeof source.updatedAt === 'string' ? source.updatedAt : undefined,
  }
}

export function normalizeTodoGroup(value: unknown): TodoGroup | null {
  const source = recordOf(value)
  if (!source) return null
  const id = finiteInteger(source.id)
  const title = String(source.title ?? '').trim()
  if (id == null || id <= 0 || !title) return null
  return { id, title, collapsed: source.collapsed === true }
}

export function isImportant(task: TodoItem): boolean {
  return task.important || task.priority === 'high' || task.priority === 'medium'
}

export function isUrgent(task: TodoItem, now = new Date()): boolean {
  if (!task.dueAt) return false
  const due = new Date(task.dueAt)
  if (Number.isNaN(due.getTime())) return false
  return due.getTime() <= now.getTime() + 48 * 60 * 60 * 1000
}

export function matchesTodoFilters(
  task: TodoItem,
  filters: TodoFilters,
  now = new Date(),
): boolean {
  if (filters.priority !== 'all' && task.priority !== filters.priority) return false
  if (filters.listId !== 'all' && task.groupId !== filters.listId) return false
  if (filters.tag && !task.tags.some(tag => tag.toLowerCase() === filters.tag.toLowerCase())) return false

  if (filters.date === 'all') return true
  if (filters.date === 'no-date') return !task.dueAt
  if (!task.dueAt) return false
  const due = new Date(task.dueAt)
  if (Number.isNaN(due.getTime())) return false
  if (filters.date === 'overdue') return due.getTime() < now.getTime()
  const dayStart = new Date(now)
  dayStart.setHours(0, 0, 0, 0)
  if (filters.date === 'today') {
    const dayEnd = new Date(dayStart)
    dayEnd.setDate(dayEnd.getDate() + 1)
    return due >= dayStart && due < dayEnd
  }
  const weekdayOffset = (now.getDay() + 6) % 7
  const weekStart = new Date(dayStart)
  weekStart.setDate(weekStart.getDate() - weekdayOffset)
  const weekEnd = new Date(weekStart)
  weekEnd.setDate(weekEnd.getDate() + 7)
  return due >= weekStart && due < weekEnd
}

export function compareTodoByDue(left: TodoItem, right: TodoItem): number {
  if (left.dueAt && right.dueAt) {
    const difference = new Date(left.dueAt).getTime() - new Date(right.dueAt).getTime()
    if (difference !== 0) return difference
  } else if (left.dueAt) {
    return -1
  } else if (right.dueAt) {
    return 1
  }
  const priorityRank: Record<TodoPriority, number> = { high: 3, medium: 2, low: 1, none: 0 }
  return priorityRank[right.priority] - priorityRank[left.priority] || left.id - right.id
}

export function advanceDueAt(dueAt: string | undefined, recurrence: TodoRecurrence): string | undefined {
  if (!dueAt || recurrence === 'none') return undefined
  const source = new Date(dueAt)
  if (Number.isNaN(source.getTime())) return undefined
  const next = new Date(source)
  if (recurrence === 'daily') next.setDate(next.getDate() + 1)
  if (recurrence === 'weekdays') {
    do {
      next.setDate(next.getDate() + 1)
    } while (next.getDay() === 0 || next.getDay() === 6)
  }
  if (recurrence === 'weekly') next.setDate(next.getDate() + 7)
  if (recurrence === 'monthly') next.setMonth(next.getMonth() + 1)
  if (recurrence === 'yearly') next.setFullYear(next.getFullYear() + 1)
  return next.toISOString()
}

export function toDateTimeLocal(value?: string): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const pad = (number: number) => String(number).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function fromDateTimeLocal(value: string): string | undefined {
  if (!value) return undefined
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? undefined : date.toISOString()
}

export function formatDueAt(value?: string, now = new Date()): string {
  if (!value) return '未排期'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '日期无效'
  const sameDay = date.toDateString() === now.toDateString()
  const tomorrow = new Date(now)
  tomorrow.setDate(tomorrow.getDate() + 1)
  const isTomorrow = date.toDateString() === tomorrow.toDateString()
  const time = date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
  if (date.getTime() < now.getTime()) return `已逾期 · ${date.toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' })} ${time}`
  if (sameDay) return `今天 ${time}`
  if (isTomorrow) return `明天 ${time}`
  return date.toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' }) + ` ${time}`
}
