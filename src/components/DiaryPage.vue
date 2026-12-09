<script setup lang="ts">
import {
  computed,
  inject,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
} from 'vue'
import { selectedProjectId, weatherData } from '../store'
import {
  addWidget,
  deleteDiaryEntry,
  getDiaryEntries,
  getDiaryEntry,
  getProjects,
  getWidgets,
  saveDiaryEntry,
} from '../db'
import { getItem, setItem } from '../storage'
import { todayStr } from '../utils/date'
import { askConfirm, notify } from '../utils/feedback'
import { WIDGETS } from './content_component/registry'
import type { WidgetInstance } from '../db'
import type { DiaryEntry, Project } from '../types'

interface MoodOption {
  key: string
  emoji: string
  label: string
  tone: string
}

interface WeatherOption {
  key: string
  emoji: string
  label: string
}

const MOODS: MoodOption[] = [
  { key: 'joyful', emoji: '😄', label: '开心', tone: '#f4b942' },
  { key: 'good', emoji: '🙂', label: '不错', tone: '#4fb477' },
  { key: 'calm', emoji: '😌', label: '平静', tone: '#5aa9a1' },
  { key: 'tired', emoji: '😴', label: '疲惫', tone: '#7c8aa5' },
  { key: 'low', emoji: '😔', label: '低落', tone: '#6887ad' },
  { key: 'stressed', emoji: '😤', label: '烦躁', tone: '#d97757' },
]

const WEATHERS: WeatherOption[] = [
  { key: 'sunny', emoji: '☀️', label: '晴' },
  { key: 'cloudy', emoji: '⛅', label: '多云' },
  { key: 'rainy', emoji: '🌧️', label: '雨' },
  { key: 'snowy', emoji: '❄️', label: '雪' },
  { key: 'windy', emoji: '🍃', label: '有风' },
]

const PROMPTS = [
  '今天有什么小事，值得未来的你重新读一遍？',
  '此刻最让你感到踏实的是什么？',
  '如果今天只留下一个画面，你会选哪一个？',
  '最近有什么念头反复出现？它想提醒你什么？',
  '今天你为自己做的最好的一件事是什么？',
  '有什么话想说，但还没有找到合适的人听？',
  '今天有哪些微小的好运？',
  '写下一件你想在明天继续做的事。',
  '最近哪一刻让你觉得时间慢了下来？',
  '给一个月后的自己留一句话。',
]

const openAddModal = inject<() => void>('openAddModal')

const project = ref<Project | null>(null)
const diaryWidgets = ref<WidgetInstance[]>([])
const diaryWidgetId = ref<number | null>(null)
const entries = ref<DiaryEntry[]>([])
const selectedDate = ref(todayStr())
const currentEntryId = ref<number>()
const entryTitle = ref('')
const entryContent = ref('')
const entryMood = ref('')
const entryTagsInput = ref('')
const entryFavorite = ref(false)
const entryWeather = ref('')
const entryLocation = ref('')
const saveState = ref<'saved' | 'saving' | 'dirty'>('saved')
const pageLoading = ref(true)
const searchQuery = ref('')
const listMode = ref<'all' | 'favorites'>('all')
const selectedTag = ref('')
const previewMode = ref(false)
const focusMode = ref(false)
const mobileLibraryOpen = ref(false)
const mobileInsightsOpen = ref(false)
const mobileActionsOpen = ref(false)
const contentInputRef = ref<HTMLTextAreaElement>()
const monthCursor = ref(new Date(new Date().getFullYear(), new Date().getMonth(), 1))

let ignoreAutosave = true
let saveTimer: number | undefined
let saveChain: Promise<void> = Promise.resolve()
let editVersion = 0
let loadToken = 0
let pageToken = 0

function parseDate(value: string): Date {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return new Date()
  const [year, month, day] = value.split('-').map(Number)
  return new Date(year, month - 1, day)
}

function dateKey(value: Date): string {
  return `${value.getFullYear()}-${String(value.getMonth() + 1).padStart(2, '0')}-${String(value.getDate()).padStart(2, '0')}`
}

function weatherFromCode(code: number | undefined): string {
  if (code == null) return ''
  if (code === 0) return 'sunny'
  if (code <= 3) return 'cloudy'
  if (code >= 71 && code <= 86) return 'snowy'
  if ((code >= 51 && code <= 67) || (code >= 80 && code <= 99)) return 'rainy'
  return 'windy'
}

function moodMeta(key: string): MoodOption {
  return MOODS.find(item => item.key === key)
    || { key: '', emoji: '·', label: '', tone: '#9ca3af' }
}

const selectedDateObject = computed(() => parseDate(selectedDate.value))
const selectedMood = computed(() => moodMeta(entryMood.value))
const parsedTags = computed(() => (
  entryTagsInput.value
    .split(/[,，]/)
    .map(tag => tag.trim().replace(/^#+/, ''))
    .filter(Boolean)
    .slice(0, 8)
))
const characterCount = computed(() => entryContent.value.replace(/\s/g, '').length)
const savedDates = computed(() => new Set(entries.value.map(entry => entry.date)))
const favoriteCount = computed(() => entries.value.filter(entry => entry.favorite).length)
const totalCharacterCount = computed(() => entries.value.reduce(
  (sum, entry) => sum + entry.content.replace(/\s/g, '').length,
  0,
))

const normalizedSearch = computed(() => searchQuery.value.trim().toLocaleLowerCase())
const filteredEntries = computed(() => entries.value.filter((entry) => {
  if (listMode.value === 'favorites' && !entry.favorite) return false
  if (selectedTag.value && !entry.tags.includes(selectedTag.value)) return false
  if (!normalizedSearch.value) return true
  return [
    entry.title,
    entry.content,
    entry.location || '',
    entry.tags.join(' '),
    moodMeta(entry.mood).label,
  ].join(' ').toLocaleLowerCase().includes(normalizedSearch.value)
}))

const allTags = computed(() => {
  const counts = new Map<string, number>()
  for (const entry of entries.value) {
    for (const tag of entry.tags) counts.set(tag, (counts.get(tag) || 0) + 1)
  }
  return [...counts.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0], 'zh-CN'))
    .slice(0, 12)
    .map(([tag]) => tag)
})

const streak = computed(() => {
  const cursor = parseDate(todayStr())
  if (!savedDates.value.has(todayStr())) cursor.setDate(cursor.getDate() - 1)
  let total = 0
  while (savedDates.value.has(dateKey(cursor))) {
    total++
    cursor.setDate(cursor.getDate() - 1)
  }
  return total
})

const longestStreak = computed(() => {
  const dates = [...savedDates.value].sort()
  let longest = 0
  let current = 0
  let previous: Date | null = null
  for (const value of dates) {
    const parsed = parseDate(value)
    if (previous) {
      const next = new Date(previous)
      next.setDate(next.getDate() + 1)
      current = dateKey(next) === value ? current + 1 : 1
    } else {
      current = 1
    }
    longest = Math.max(longest, current)
    previous = parsed
  }
  return longest
})

const calendarLabel = computed(() => (
  `${monthCursor.value.getFullYear()} 年 ${monthCursor.value.getMonth() + 1} 月`
))

const calendarDays = computed(() => {
  const year = monthCursor.value.getFullYear()
  const month = monthCursor.value.getMonth()
  const first = new Date(year, month, 1)
  const start = new Date(year, month, 1 - ((first.getDay() + 6) % 7))
  return Array.from({ length: 42 }, (_, index) => {
    const date = new Date(start)
    date.setDate(start.getDate() + index)
    const key = dateKey(date)
    return {
      key,
      day: date.getDate(),
      inMonth: date.getMonth() === month,
      isToday: key === todayStr(),
      isSelected: key === selectedDate.value,
      hasEntry: savedDates.value.has(key),
      future: key > todayStr(),
    }
  })
})

const monthEntries = computed(() => {
  const prefix = `${monthCursor.value.getFullYear()}-${String(monthCursor.value.getMonth() + 1).padStart(2, '0')}`
  return entries.value.filter(entry => entry.date.startsWith(prefix))
})

const monthCharacters = computed(() => monthEntries.value.reduce(
  (sum, entry) => sum + entry.content.replace(/\s/g, '').length,
  0,
))

const onThisDay = computed(() => {
  const suffix = selectedDate.value.slice(4)
  return entries.value
    .filter(entry => (
      entry.date.endsWith(suffix)
      && Number(entry.date.slice(0, 4)) < selectedDateObject.value.getFullYear()
    ))
    .sort((a, b) => b.date.localeCompare(a.date))
    .slice(0, 3)
})

const dailyPrompt = computed(() => {
  const start = new Date(selectedDateObject.value.getFullYear(), 0, 0)
  const day = Math.floor((selectedDateObject.value.getTime() - start.getTime()) / 86_400_000)
  return PROMPTS[day % PROMPTS.length]
})

function entryPreview(entry: DiaryEntry): string {
  const value = entry.content
    .replace(/[#>*_`~\-]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
  return value || entry.title || '这一天没有留下正文'
}

function formatRelative(value: Date): string {
  const diff = Date.now() - new Date(value).getTime()
  if (diff < 60_000) return '刚刚'
  if (diff < 3_600_000) return `${Math.max(1, Math.floor(diff / 60_000))} 分钟前`
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} 小时前`
  if (diff < 604_800_000) return `${Math.floor(diff / 86_400_000)} 天前`
  return new Date(value).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' })
}

async function loadAllEntries() {
  if (diaryWidgetId.value == null) {
    entries.value = []
    return
  }
  entries.value = await getDiaryEntries(diaryWidgetId.value)
  entries.value.sort((a, b) => (
    b.date.localeCompare(a.date)
    || new Date(b.updatedAt).getTime() - new Date(a.updatedAt).getTime()
  ))
}

async function loadDate(value: string) {
  const token = ++loadToken
  ignoreAutosave = true
  const stored = diaryWidgetId.value == null
    ? null
    : await getDiaryEntry(diaryWidgetId.value, value)
  if (token !== loadToken || selectedDate.value !== value) return

  currentEntryId.value = stored?.id
  entryTitle.value = stored?.title || ''
  entryContent.value = stored?.content || ''
  entryMood.value = stored?.mood || ''
  entryTagsInput.value = stored?.tags?.join(', ') || ''
  entryFavorite.value = stored?.favorite ?? false
  entryWeather.value = stored?.weather || ''
  entryLocation.value = stored?.location || ''
  saveState.value = 'saved'
  await nextTick()
  if (token === loadToken) ignoreAutosave = false
}

async function loadPage() {
  const token = ++pageToken
  await flushSave()
  pageLoading.value = true
  entries.value = []
  diaryWidgets.value = []
  diaryWidgetId.value = null
  project.value = null

  if (selectedProjectId.value == null) {
    pageLoading.value = false
    return
  }

  const [projects, widgets] = await Promise.all([
    getProjects(),
    getWidgets(selectedProjectId.value),
  ])
  if (token !== pageToken) return

  project.value = projects.find(item => item.id === selectedProjectId.value) || null
  diaryWidgets.value = widgets.filter(widget => widget.type === 'diary')

  const storedWidgetId = Number(getItem(`diary-page-widget-${selectedProjectId.value}`) || 0)
  let chosen = diaryWidgets.value.find(widget => widget.id === storedWidgetId)
    || diaryWidgets.value[0]

  if (!chosen) {
    const defaultPosition = WIDGETS.find(widget => widget.type === 'diary')?.defaultPos || { x: 272, y: 6 }
    const id = await addWidget('diary', defaultPosition.x, defaultPosition.y, selectedProjectId.value)
    chosen = {
      id,
      type: 'diary',
      x: defaultPosition.x,
      y: defaultPosition.y,
      projectId: selectedProjectId.value,
    }
    diaryWidgets.value = [chosen]
  }

  diaryWidgetId.value = chosen.id ?? null
  if (diaryWidgetId.value != null) {
    setItem(`diary-page-widget-${selectedProjectId.value}`, String(diaryWidgetId.value))
  }

  selectedDate.value = todayStr()
  const today = new Date()
  monthCursor.value = new Date(today.getFullYear(), today.getMonth(), 1)
  await loadAllEntries()
  await loadDate(selectedDate.value)
  pageLoading.value = false
}

function scheduleSave() {
  if (ignoreAutosave || pageLoading.value) return
  editVersion++
  saveState.value = 'dirty'
  if (saveTimer != null) window.clearTimeout(saveTimer)
  saveTimer = window.setTimeout(() => {
    saveChain = saveChain.then(persistCurrentEntry).catch(() => {
      saveState.value = 'dirty'
    })
  }, 500)
}

async function persistCurrentEntry() {
  if (diaryWidgetId.value == null || ignoreAutosave) return
  const version = editVersion
  const snapshot = {
    widgetId: diaryWidgetId.value,
    date: selectedDate.value,
    title: entryTitle.value.trim(),
    content: entryContent.value,
    mood: entryMood.value,
    tags: parsedTags.value,
    favorite: entryFavorite.value,
    weather: entryWeather.value,
    location: entryLocation.value.trim(),
  }
  const hasValue = Boolean(
    snapshot.title
    || snapshot.content.trim()
    || snapshot.mood
    || snapshot.tags.length
    || snapshot.favorite
    || snapshot.weather
    || snapshot.location
  )

  saveState.value = 'saving'
  try {
    if (!hasValue) {
      if (currentEntryId.value != null) await deleteDiaryEntry(currentEntryId.value)
      currentEntryId.value = undefined
    } else {
      currentEntryId.value = await saveDiaryEntry(currentEntryId.value, snapshot)
    }
    await loadAllEntries()
    if (editVersion === version) saveState.value = 'saved'
  } catch {
    saveState.value = 'dirty'
    notify('日记保存失败，请稍后重试', 'error')
  }
}

function flushSave(): Promise<void> {
  if (saveTimer != null) {
    window.clearTimeout(saveTimer)
    saveTimer = undefined
  }
  saveChain = saveChain.then(persistCurrentEntry).catch(() => {
    saveState.value = 'dirty'
  })
  return saveChain
}

async function openDate(value: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || value > todayStr()) return
  await flushSave()
  if (value === selectedDate.value) return
  selectedDate.value = value
  const parsed = parseDate(value)
  monthCursor.value = new Date(parsed.getFullYear(), parsed.getMonth(), 1)
  await loadDate(value)
  mobileLibraryOpen.value = false
  mobileInsightsOpen.value = false
  mobileActionsOpen.value = false
}

function openMobileAction(action: 'preview' | 'focus' | 'insights' | 'export') {
  mobileActionsOpen.value = false
  if (action === 'preview') {
    previewMode.value = !previewMode.value
    return
  }
  if (action === 'focus') {
    focusMode.value = !focusMode.value
    mobileInsightsOpen.value = false
    return
  }
  if (action === 'insights') {
    mobileInsightsOpen.value = true
    mobileLibraryOpen.value = false
    return
  }
  exportMarkdown()
}

async function shiftDate(days: number) {
  const date = parseDate(selectedDate.value)
  date.setDate(date.getDate() + days)
  const next = dateKey(date)
  if (next <= todayStr()) await openDate(next)
}

function shiftMonth(delta: number) {
  monthCursor.value = new Date(
    monthCursor.value.getFullYear(),
    monthCursor.value.getMonth() + delta,
    1,
  )
}

async function switchDiaryWidget(event: Event) {
  const id = Number((event.target as HTMLSelectElement).value)
  if (!id || id === diaryWidgetId.value) return
  await flushSave()
  diaryWidgetId.value = id
  if (selectedProjectId.value != null) {
    setItem(`diary-page-widget-${selectedProjectId.value}`, String(id))
  }
  await loadAllEntries()
  await loadDate(selectedDate.value)
}

function selectMood(key: string) {
  entryMood.value = entryMood.value === key ? '' : key
}

function toggleFavorite() {
  entryFavorite.value = !entryFavorite.value
}

function insertPrompt() {
  if (entryContent.value.trim()) {
    entryContent.value = `${entryContent.value.trimEnd()}\n\n> ${dailyPrompt.value}\n\n`
  } else {
    entryContent.value = `> ${dailyPrompt.value}\n\n`
  }
  previewMode.value = false
  nextTick(() => {
    const input = contentInputRef.value
    if (!input) return
    input.focus()
    input.setSelectionRange(input.value.length, input.value.length)
  })
}

function insertMarkdown(prefix: string, suffix = '', placeholder = '') {
  const input = contentInputRef.value
  if (!input) return
  const start = input.selectionStart
  const end = input.selectionEnd
  const selected = entryContent.value.slice(start, end) || placeholder
  entryContent.value = `${entryContent.value.slice(0, start)}${prefix}${selected}${suffix}${entryContent.value.slice(end)}`
  const cursor = start + prefix.length + selected.length
  nextTick(() => {
    input.focus()
    input.setSelectionRange(cursor, cursor)
  })
}

function escapeHtml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#039;')
}

function inlineMarkdown(value: string): string {
  return escapeHtml(value)
    .replace(/`([^`]+)`/g, '<code>$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/~~([^~]+)~~/g, '<del>$1</del>')
    .replace(/\*([^*]+)\*/g, '<em>$1</em>')
}

const previewHtml = computed(() => {
  const source = entryContent.value
  if (!source.trim()) return '<p class="preview-empty">正文会在这里呈现。</p>'
  const output: string[] = []
  let list: 'ul' | 'ol' | null = null
  let inCode = false
  let codeLines: string[] = []
  const closeList = () => {
    if (list) output.push(`</${list}>`)
    list = null
  }

  for (const rawLine of source.split(/\r?\n/)) {
    if (rawLine.trim().startsWith('```')) {
      closeList()
      if (inCode) {
        output.push(`<pre><code>${escapeHtml(codeLines.join('\n'))}</code></pre>`)
        codeLines = []
        inCode = false
      } else {
        inCode = true
      }
      continue
    }
    if (inCode) {
      codeLines.push(rawLine)
      continue
    }
    const line = rawLine.trim()
    if (!line) {
      closeList()
      continue
    }
    const heading = line.match(/^(#{1,3})\s+(.+)$/)
    if (heading) {
      closeList()
      output.push(`<h${heading[1].length}>${inlineMarkdown(heading[2])}</h${heading[1].length}>`)
      continue
    }
    if (/^---+$/.test(line)) {
      closeList()
      output.push('<hr>')
      continue
    }
    if (line.startsWith('> ')) {
      closeList()
      output.push(`<blockquote>${inlineMarkdown(line.slice(2))}</blockquote>`)
      continue
    }
    if (line.startsWith('- ')) {
      if (list !== 'ul') {
        closeList()
        output.push('<ul>')
        list = 'ul'
      }
      output.push(`<li>${inlineMarkdown(line.slice(2))}</li>`)
      continue
    }
    const ordered = line.match(/^\d+\.\s+(.+)$/)
    if (ordered) {
      if (list !== 'ol') {
        closeList()
        output.push('<ol>')
        list = 'ol'
      }
      output.push(`<li>${inlineMarkdown(ordered[1])}</li>`)
      continue
    }
    closeList()
    output.push(`<p>${inlineMarkdown(line)}</p>`)
  }
  closeList()
  if (inCode && codeLines.length) {
    output.push(`<pre><code>${escapeHtml(codeLines.join('\n'))}</code></pre>`)
  }
  return output.join('')
})

async function deleteCurrentEntry() {
  const exists = currentEntryId.value != null
    || entryTitle.value
    || entryContent.value
    || entryMood.value
    || entryTagsInput.value
  if (!exists) return
  const confirmed = await askConfirm(
    '删除这一天的日记？此操作不可恢复。',
    '删除日记',
    { confirmText: '删除', danger: true },
  )
  if (!confirmed) return

  if (currentEntryId.value != null) await deleteDiaryEntry(currentEntryId.value)
  ignoreAutosave = true
  currentEntryId.value = undefined
  entryTitle.value = ''
  entryContent.value = ''
  entryMood.value = ''
  entryTagsInput.value = ''
  entryFavorite.value = false
  entryWeather.value = ''
  entryLocation.value = ''
  await nextTick()
  ignoreAutosave = false
  saveState.value = 'saved'
  await loadAllEntries()
  notify('日记已删除', 'success')
}

function exportMarkdown() {
  const sorted = [...entries.value].sort((a, b) => a.date.localeCompare(b.date))
  const markdown = sorted.map((entry) => {
    const mood = moodMeta(entry.mood)
    return [
      `# ${entry.date}${mood.label ? ` · ${mood.emoji} ${mood.label}` : ''}`,
      entry.title ? `## ${entry.title}` : '',
      entry.location ? `地点：${entry.location}` : '',
      entry.content.trim(),
      entry.tags.map(tag => `#${tag}`).join(' '),
    ].filter(Boolean).join('\n\n')
  }).join('\n\n---\n\n')
  const blob = new Blob([markdown || '# 页巢日记\n\n还没有日记。'], {
    type: 'text/markdown;charset=utf-8',
  })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = `页巢日记-${todayStr()}.md`
  document.body.appendChild(anchor)
  anchor.click()
  document.body.removeChild(anchor)
  URL.revokeObjectURL(url)
}

function onGlobalKeydown(event: KeyboardEvent) {
  if (!(event.ctrlKey || event.metaKey)) return
  if (event.key.toLocaleLowerCase() === 's') {
    event.preventDefault()
    void flushSave()
  }
  if (event.key.toLocaleLowerCase() === 'n') {
    event.preventDefault()
    void openDate(todayStr())
  }
  if (event.shiftKey && event.key.toLocaleLowerCase() === 'f') {
    event.preventDefault()
    focusMode.value = !focusMode.value
  }
}

watch(
  [entryTitle, entryContent, entryMood, entryTagsInput, entryFavorite, entryWeather, entryLocation],
  scheduleSave,
  { flush: 'post' },
)

watch(selectedProjectId, () => {
  void loadPage()
})

onMounted(() => {
  if (!entryWeather.value) entryWeather.value = weatherFromCode(weatherData.value?.code)
  if (!entryLocation.value) entryLocation.value = weatherData.value?.location || ''
  void loadPage()
  document.addEventListener('keydown', onGlobalKeydown)
})

onBeforeUnmount(() => {
  if (saveTimer != null) window.clearTimeout(saveTimer)
  void flushSave()
  document.removeEventListener('keydown', onGlobalKeydown)
})
</script>

<template>
  <main
    class="diary-page"
    :class="{
      'focus-mode': focusMode,
      'mobile-library-open': mobileLibraryOpen,
      'mobile-insights-open': mobileInsightsOpen,
    }"
  >
    <aside class="diary-library">
      <header class="diary-library-header">
        <div>
          <p class="diary-eyebrow">PRIVATE JOURNAL</p>
          <h1>日记</h1>
        </div>
        <button type="button" class="diary-new-button" title="回到今天" @click="openDate(todayStr())">
          ＋
        </button>
      </header>

      <div v-if="project" class="diary-project-strip">
        <span class="diary-project-dot" :style="{ background: project.color }"></span>
        <span>{{ project.icon }} {{ project.name }}</span>
        <span>{{ entries.length }} 篇</span>
      </div>

      <select
        v-if="diaryWidgets.length > 1"
        class="diary-widget-select"
        :value="diaryWidgetId || ''"
        aria-label="切换日记数据"
        @change="switchDiaryWidget"
      >
        <option v-for="(widget, index) in diaryWidgets" :key="widget.id" :value="widget.id">
          日记空间 {{ index + 1 }}
        </option>
      </select>

      <label class="diary-search">
        <span aria-hidden="true">⌕</span>
        <input v-model="searchQuery" type="search" placeholder="搜索标题、正文、标签…" />
        <button v-if="searchQuery" type="button" @click="searchQuery = ''">×</button>
      </label>

      <div class="diary-list-tabs">
        <button type="button" :class="{ active: listMode === 'all' }" @click="listMode = 'all'">全部</button>
        <button type="button" :class="{ active: listMode === 'favorites' }" @click="listMode = 'favorites'">
          收藏 <span v-if="favoriteCount">{{ favoriteCount }}</span>
        </button>
      </div>

      <div v-if="allTags.length" class="diary-tag-filter">
        <button type="button" :class="{ active: !selectedTag }" @click="selectedTag = ''">全部标签</button>
        <button
          v-for="tag in allTags"
          :key="tag"
          type="button"
          :class="{ active: selectedTag === tag }"
          @click="selectedTag = selectedTag === tag ? '' : tag"
        >#{{ tag }}</button>
      </div>

      <div class="diary-entry-list">
        <button
          v-for="entry in filteredEntries"
          :key="entry.id"
          type="button"
          class="diary-entry-row"
          :class="{ active: selectedDate === entry.date }"
          @click="openDate(entry.date)"
        >
          <span class="diary-entry-day">
            <strong>{{ entry.date.slice(8) }}</strong>
            <small>{{ parseDate(entry.date).toLocaleDateString('zh-CN', { month: 'short' }) }}</small>
          </span>
          <span class="diary-entry-main">
            <span class="diary-entry-title">
              <b>{{ entry.title || '无标题日记' }}</b>
              <i v-if="entry.favorite">★</i>
            </span>
            <span class="diary-entry-preview">{{ entryPreview(entry) }}</span>
            <span class="diary-entry-meta">
              <span v-if="entry.mood">{{ moodMeta(entry.mood).emoji }}</span>
              <span>{{ formatRelative(entry.updatedAt) }}</span>
              <span v-for="tag in entry.tags.slice(0, 2)" :key="tag">#{{ tag }}</span>
            </span>
          </span>
        </button>

        <div v-if="pageLoading" class="diary-list-state">正在翻开日记本…</div>
        <div v-else-if="filteredEntries.length === 0" class="diary-list-state">
          <span>{{ entries.length ? '没有匹配的日记' : '第一页，从今天开始' }}</span>
          <button v-if="!entries.length" type="button" @click="openDate(todayStr())">写第一篇</button>
        </div>
      </div>

      <footer class="diary-library-footer">
        <span><b>{{ streak }}</b> 天连续记录</span>
        <span>{{ totalCharacterCount.toLocaleString() }} 字</span>
      </footer>
    </aside>

    <section v-if="selectedProjectId === null" class="diary-no-project">
      <span>📔</span>
      <h2>先为日记选一个归属</h2>
      <p>日记会跟随当前项目独立保存，并继续兼容工作台里的日记组件。</p>
      <button type="button" @click="openAddModal?.()">新建项目</button>
    </section>

    <section v-else class="diary-editor">
      <header class="diary-mobile-titlebar">
        <div>
          <span>PRIVATE JOURNAL</span>
          <h1>日记</h1>
        </div>
      </header>
      <header class="diary-editor-bar">
        <div class="diary-date-line">
          <button
            type="button"
            class="diary-mobile-library-button"
            title="日记列表"
            @click="mobileLibraryOpen = !mobileLibraryOpen"
          >☰</button>
          <button type="button" title="前一天" @click="shiftDate(-1)">‹</button>
          <span>{{ selectedDateObject.toLocaleDateString('zh-CN', { year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' }) }}</span>
          <button type="button" title="后一天" :disabled="selectedDate === todayStr()" @click="shiftDate(1)">›</button>
        </div>
        <div class="diary-editor-actions">
          <span class="diary-save-state" :class="saveState">
            <i></i>{{ saveState === 'saving' ? '正在保存' : saveState === 'dirty' ? '等待保存' : '已保存' }}
          </span>
          <button type="button" @click="previewMode = !previewMode">{{ previewMode ? '编辑' : '预览' }}</button>
          <button type="button" @click="focusMode = !focusMode">{{ focusMode ? '退出专注' : '专注' }}</button>
          <button type="button" @click="exportMarkdown">导出</button>
          <button
            type="button"
            class="diary-mobile-more-button"
            aria-label="更多日记操作"
            :aria-expanded="mobileActionsOpen"
            @click="mobileActionsOpen = !mobileActionsOpen"
          >⋯</button>
          <div v-if="mobileActionsOpen" class="diary-mobile-actions-menu">
            <button type="button" @click="openMobileAction('preview')">
              {{ previewMode ? '返回编辑' : '预览正文' }}
            </button>
            <button type="button" @click="openMobileAction('focus')">
              {{ focusMode ? '退出专注' : '专注写作' }}
            </button>
            <button type="button" @click="openMobileAction('insights')">日记信息</button>
            <button type="button" @click="openMobileAction('export')">导出 Markdown</button>
          </div>
        </div>
      </header>

      <div class="diary-paper-stage">
        <article class="diary-paper">
          <div class="diary-title-row">
            <input v-model="entryTitle" maxlength="80" placeholder="为今天写一个标题" />
            <button
              type="button"
              class="diary-favorite-button"
              :class="{ active: entryFavorite }"
              title="收藏这一天"
              @click="toggleFavorite"
            >★</button>
          </div>

          <div class="diary-mood-row">
            <button
              v-for="mood in MOODS"
              :key="mood.key"
              type="button"
              class="diary-mood"
              :class="{ selected: entryMood === mood.key }"
              :style="{ '--mood-tone': mood.tone }"
              :title="mood.label"
              @click="selectMood(mood.key)"
            >
              <span>{{ mood.emoji }}</span>
              <small>{{ mood.label }}</small>
            </button>
            <span v-if="selectedMood.label" class="diary-selected-mood">{{ selectedMood.label }}</span>
          </div>

          <div v-if="!previewMode" class="diary-writing">
            <div class="diary-format-bar">
              <button type="button" title="一级标题" @click="insertMarkdown('# ', '', '标题')">H1</button>
              <button type="button" title="二级标题" @click="insertMarkdown('## ', '', '小标题')">H2</button>
              <button type="button" title="粗体" @click="insertMarkdown('**', '**', '重点')"><b>B</b></button>
              <button type="button" title="斜体" @click="insertMarkdown('*', '*', '文字')"><i>I</i></button>
              <button type="button" title="引用" @click="insertMarkdown('> ', '', '引用')">❝</button>
              <button type="button" title="列表" @click="insertMarkdown('- ', '', '列表项')">•</button>
              <button type="button" title="分隔线" @click="insertMarkdown('\n---\n')">—</button>
            </div>
            <textarea
              ref="contentInputRef"
              v-model="entryContent"
              class="diary-content-input"
              placeholder="今天发生了什么？此刻在想什么？&#10;&#10;支持 Markdown：# 标题、**粗体**、> 引用、- 列表"
              spellcheck="false"
            ></textarea>
          </div>
          <div v-else class="diary-preview" v-html="previewHtml"></div>

          <footer class="diary-paper-footer">
            <span>{{ characterCount.toLocaleString() }} 字</span>
            <span>{{ entryWeather ? WEATHERS.find(item => item.key === entryWeather)?.emoji : '' }}</span>
            <button
              v-if="currentEntryId || entryTitle || entryContent || entryMood || entryTagsInput"
              type="button"
              class="diary-delete-button"
              @click="deleteCurrentEntry"
            >删除</button>
            <button v-if="selectedDate !== todayStr()" type="button" @click="openDate(todayStr())">回到今天</button>
          </footer>
        </article>
      </div>
    </section>

    <aside v-if="!focusMode && selectedProjectId !== null" class="diary-insights">
      <section class="diary-card">
        <header class="diary-calendar-head">
          <button type="button" @click="shiftMonth(-1)">‹</button>
          <strong>{{ calendarLabel }}</strong>
          <button type="button" @click="shiftMonth(1)">›</button>
        </header>
        <div class="diary-calendar-weekdays">
          <span v-for="day in ['一', '二', '三', '四', '五', '六', '日']" :key="day">{{ day }}</span>
        </div>
        <div class="diary-calendar-grid">
          <button
            v-for="cell in calendarDays"
            :key="cell.key"
            type="button"
            class="diary-calendar-day"
            :class="{
              muted: !cell.inMonth,
              today: cell.isToday,
              selected: cell.isSelected,
              'has-entry': cell.hasEntry,
              future: cell.future,
            }"
            :title="cell.key"
            @click="openDate(cell.key)"
          >
            <span>{{ cell.day }}</span>
            <i v-if="cell.hasEntry"></i>
          </button>
        </div>
        <div class="diary-month-summary">
          <span><b>{{ monthEntries.length }}</b> 篇</span>
          <span><b>{{ monthCharacters.toLocaleString() }}</b> 字</span>
        </div>
      </section>

      <section class="diary-card">
        <p class="diary-card-label">WRITING RHYTHM</p>
        <div class="diary-stats">
          <div><strong>{{ streak }}</strong><span>连续天数</span></div>
          <div><strong>{{ longestStreak }}</strong><span>最长连续</span></div>
          <div><strong>{{ savedDates.size }}</strong><span>记录天数</span></div>
          <div><strong>{{ entries.length }}</strong><span>全部篇数</span></div>
        </div>
      </section>

      <section class="diary-card diary-details-card">
        <p class="diary-card-label">THIS ENTRY</p>
        <label class="diary-detail-field">
          <span>天气</span>
          <div class="diary-weather-row">
            <button
              v-for="weather in WEATHERS"
              :key="weather.key"
              type="button"
              :class="{ active: entryWeather === weather.key }"
              :title="weather.label"
              @click="entryWeather = entryWeather === weather.key ? '' : weather.key"
            >{{ weather.emoji }}</button>
          </div>
        </label>
        <label class="diary-detail-field">
          <span>地点</span>
          <input v-model="entryLocation" maxlength="40" placeholder="在哪里写下这段？" />
        </label>
        <label class="diary-detail-field">
          <span>标签</span>
          <input v-model="entryTagsInput" maxlength="140" placeholder="生活, 工作, 灵感" />
        </label>
        <div v-if="parsedTags.length" class="diary-tag-preview">
          <span v-for="tag in parsedTags" :key="tag">#{{ tag }}</span>
        </div>
      </section>

      <section class="diary-card diary-prompt-card">
        <p class="diary-card-label">A SMALL PROMPT</p>
        <p>{{ dailyPrompt }}</p>
        <button type="button" @click="insertPrompt">写这个</button>
      </section>

      <section v-if="onThisDay.length" class="diary-card diary-memory-card">
        <p class="diary-card-label">ON THIS DAY</p>
        <button
          v-for="entry in onThisDay"
          :key="entry.id"
          type="button"
          @click="openDate(entry.date)"
        >
          <span>{{ entry.date.slice(0, 4) }}</span>
          <b>{{ entry.title || '无标题日记' }}</b>
          <small>{{ entryPreview(entry) }}</small>
        </button>
      </section>
    </aside>

    <button
      v-if="mobileLibraryOpen || mobileInsightsOpen || mobileActionsOpen"
      type="button"
      class="diary-mobile-backdrop"
      aria-label="关闭面板"
      @click="mobileLibraryOpen = false; mobileInsightsOpen = false; mobileActionsOpen = false"
    />
  </main>
</template>

<style scoped>
.diary-page {
  --diary-library-width: 304px;
  --diary-insights-width: 296px;
  min-width: 0;
  flex: 1;
  height: 100%;
  display: grid;
  grid-template-columns: var(--diary-library-width) minmax(420px, 1fr) var(--diary-insights-width);
  overflow: hidden;
  color: var(--color-ink);
  background: var(--color-bg);
}
.diary-page.focus-mode {
  grid-template-columns: 0 minmax(0, 1fr) 0;
}
.diary-page.focus-mode .diary-library,
.diary-page.focus-mode .diary-insights {
  display: none;
}

.diary-library {
  min-width: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border-right: 1px solid var(--color-border);
  background: color-mix(in srgb, var(--color-paper) 86%, var(--color-surface-soft));
}
.diary-library-header {
  flex: none;
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  padding: 22px 17px 13px;
}
.diary-eyebrow,
.diary-card-label {
  color: var(--color-ink-3);
  font-family: var(--font-mono);
  font-size: 0.57rem;
  letter-spacing: 0.13em;
}
.diary-library-header h1 {
  margin-top: 2px;
  font-family: Georgia, 'Songti SC', serif;
  font-size: 1.85rem;
  font-weight: 500;
}
.diary-new-button {
  width: 36px;
  height: 36px;
  border: 0;
  border-radius: 50%;
  background: var(--color-primary);
  color: #fff;
  font-size: 1.35rem;
  cursor: pointer;
  box-shadow: 0 8px 20px color-mix(in srgb, var(--color-primary) 28%, transparent);
}
.diary-project-strip {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 0 13px 9px;
  padding: 8px 10px;
  border: 1px solid var(--color-line);
  border-radius: 10px;
  background: color-mix(in srgb, var(--color-surface) 80%, transparent);
  font-size: 0.7rem;
}
.diary-project-dot {
  width: 7px;
  height: 7px;
  flex: none;
  border-radius: 50%;
}
.diary-project-strip > span:nth-child(2) {
  min-width: 0;
  flex: 1;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.diary-project-strip > span:last-child { color: var(--color-ink-3); }
.diary-widget-select {
  height: 31px;
  margin: 0 13px 8px;
  padding: 0 8px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink-2);
  font: inherit;
  font-size: 0.65rem;
}
.diary-search {
  height: 35px;
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 0 13px;
  padding: 0 10px;
  border: 1px solid var(--color-border);
  border-radius: 9px;
  background: var(--color-surface);
  color: var(--color-ink-3);
}
.diary-search:focus-within {
  border-color: color-mix(in srgb, var(--color-primary) 58%, var(--color-border));
  box-shadow: 0 0 0 3px var(--color-primary-soft);
}
.diary-search input {
  min-width: 0;
  flex: 1;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--color-ink);
  font: inherit;
  font-size: 0.7rem;
}
.diary-search input::-webkit-search-cancel-button { display: none; }
.diary-search button {
  border: 0;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
}
.diary-list-tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 3px;
  margin: 9px 13px 7px;
  padding: 3px;
  border-radius: 9px;
  background: var(--ios-fill, color-mix(in srgb, var(--color-ink) 5%, transparent));
}
.diary-list-tabs button {
  height: 28px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--color-ink-2);
  font: inherit;
  font-size: 0.66rem;
  cursor: pointer;
}
.diary-list-tabs button.active {
  background: var(--color-surface);
  color: var(--color-ink);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.07);
}
.diary-list-tabs button span {
  margin-left: 2px;
  padding: 0 3px;
  border-radius: 7px;
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
  font-size: 0.56rem;
}
.diary-tag-filter {
  display: flex;
  gap: 4px;
  flex: none;
  overflow-x: auto;
  padding: 0 13px 8px;
  scrollbar-width: none;
}
.diary-tag-filter::-webkit-scrollbar { display: none; }
.diary-tag-filter button {
  flex: none;
  padding: 3px 7px;
  border: 1px solid var(--color-border);
  border-radius: 999px;
  background: transparent;
  color: var(--color-ink-3);
  font: inherit;
  font-size: 0.56rem;
  cursor: pointer;
}
.diary-tag-filter button.active {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.diary-entry-list {
  min-height: 0;
  flex: 1;
  overflow-y: auto;
  padding: 0 7px 8px;
}
.diary-entry-row {
  width: 100%;
  display: flex;
  gap: 9px;
  padding: 10px 8px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: inherit;
  text-align: left;
  cursor: pointer;
}
.diary-entry-row:hover {
  background: color-mix(in srgb, var(--color-surface) 70%, transparent);
}
.diary-entry-row.active {
  border-color: color-mix(in srgb, var(--color-primary) 34%, var(--color-border));
  background: var(--color-surface);
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.045);
}
.diary-entry-day {
  width: 34px;
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: center;
}
.diary-entry-day strong {
  font-family: Georgia, serif;
  font-size: 1.18rem;
  font-weight: 500;
  line-height: 1;
}
.diary-entry-day small {
  margin-top: 3px;
  color: var(--color-ink-3);
  font-size: 0.54rem;
}
.diary-entry-main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.diary-entry-title {
  display: flex;
  align-items: center;
  gap: 5px;
}
.diary-entry-title b {
  min-width: 0;
  overflow: hidden;
  color: var(--color-ink);
  font-size: 0.73rem;
  font-weight: 650;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.diary-entry-title i { margin-left: auto; color: #e5a62c; font-size: 0.62rem; }
.diary-entry-preview {
  display: -webkit-box;
  overflow: hidden;
  color: var(--color-ink-2);
  font-size: 0.62rem;
  line-height: 1.45;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}
.diary-entry-meta {
  display: flex;
  gap: 6px;
  overflow: hidden;
  color: var(--color-ink-3);
  font-size: 0.54rem;
  white-space: nowrap;
}
.diary-list-state {
  min-height: 170px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--color-ink-3);
  font-size: 0.67rem;
}
.diary-list-state button {
  border: 0;
  background: transparent;
  color: var(--color-primary-hover);
  font: inherit;
  cursor: pointer;
}
.diary-library-footer {
  flex: none;
  display: flex;
  justify-content: space-between;
  padding: 9px 15px 11px;
  border-top: 1px solid var(--color-line);
  color: var(--color-ink-3);
  font-size: 0.55rem;
}
.diary-library-footer b { color: var(--color-ink); font-size: 0.63rem; }

.diary-no-project {
  min-width: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  text-align: center;
}
.diary-no-project > span { font-size: 3rem; }
.diary-no-project h2 { font-family: Georgia, 'Songti SC', serif; font-size: 1.3rem; font-weight: 500; }
.diary-no-project p { max-width: 360px; color: var(--color-ink-2); font-size: 0.72rem; line-height: 1.7; }
.diary-no-project button {
  min-height: 34px;
  margin-top: 5px;
  padding: 0 13px;
  border: 0;
  border-radius: 9px;
  background: var(--color-primary);
  color: #fff;
  font: inherit;
  font-size: 0.68rem;
  cursor: pointer;
}

.diary-editor {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.diary-mobile-titlebar { display: none; }
.diary-editor-bar {
  height: 50px;
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 0 16px;
  border-bottom: 1px solid var(--color-border);
  background: color-mix(in srgb, var(--color-bg) 92%, var(--color-surface));
}
.diary-date-line {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 5px;
  color: var(--color-ink-2);
  font-size: 0.66rem;
}
.diary-date-line > span {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.diary-date-line button,
.diary-editor-actions button {
  height: 28px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--color-ink-3);
  font: inherit;
  font-size: 0.62rem;
  cursor: pointer;
}
.diary-date-line button {
  width: 25px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  font-size: 1rem;
}
.diary-mobile-library-button { display: none; }
.diary-mobile-more-button,
.diary-mobile-actions-menu,
.diary-mobile-backdrop { display: none; }
.diary-date-line button:disabled { opacity: 0.3; cursor: default; }
.diary-editor-actions { display: flex; align-items: center; gap: 2px; }
.diary-editor-actions button { padding: 0 8px; }
.diary-editor-actions button:hover { background: var(--ios-fill, var(--color-surface-soft)); color: var(--color-ink); }
.diary-save-state {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-right: 4px;
  color: var(--color-ink-3);
  font-size: 0.56rem;
  white-space: nowrap;
}
.diary-save-state i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--color-primary);
}
.diary-save-state.dirty i { background: #e5a62c; }
.diary-save-state.saving i { animation: diary-pulse 0.9s ease infinite; }
@keyframes diary-pulse { 50% { opacity: 0.28; } }
.diary-paper-stage {
  min-height: 0;
  flex: 1;
  overflow-y: auto;
  padding: 22px clamp(16px, 3.7vw, 50px) 42px;
  background:
    linear-gradient(90deg, transparent 0 36px, rgba(239, 107, 107, 0.08) 36px 37px, transparent 37px),
    radial-gradient(rgba(31, 36, 48, 0.025) 1px, transparent 1.3px);
  background-size: auto, 24px 24px;
}
.diary-paper {
  width: min(720px, 100%);
  min-height: calc(100vh - 140px);
  margin: 0 auto;
  padding: clamp(28px, 4vw, 46px) clamp(28px, 5vw, 60px) 20px;
  display: flex;
  flex-direction: column;
  border-radius: 2px 9px 9px 2px;
  background:
    linear-gradient(90deg, transparent 0 33px, rgba(239, 107, 107, 0.1) 33px 34px, transparent 34px),
    repeating-linear-gradient(180deg, transparent 0 31px, rgba(31, 36, 48, 0.035) 31px 32px),
    var(--color-paper);
  box-shadow: 0 18px 50px rgba(32, 34, 40, 0.12);
}
.diary-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--color-line);
}
.diary-title-row input {
  min-width: 0;
  flex: 1;
  border: 0;
  outline: none;
  background: transparent;
  color: var(--color-ink);
  font-family: Georgia, 'Songti SC', serif;
  font-size: clamp(1.65rem, 3vw, 2.3rem);
  font-weight: 500;
  letter-spacing: -0.02em;
}
.diary-title-row input::placeholder { color: var(--color-ink-3); opacity: 0.67; }
.diary-favorite-button {
  width: 30px;
  height: 30px;
  border: 1px solid var(--color-border);
  border-radius: 50%;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
}
.diary-favorite-button.active {
  border-color: #e8b64d;
  background: #fff7e2;
  color: #d8941f;
}
.diary-mood-row {
  display: flex;
  align-items: center;
  gap: 3px;
  flex-wrap: wrap;
  padding: 9px 0 4px;
}
.diary-mood {
  height: 27px;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 0 7px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: transparent;
  color: var(--color-ink-3);
  font: inherit;
  cursor: pointer;
}
.diary-mood span { font-size: 0.85rem; }
.diary-mood small { font-size: 0.54rem; }
.diary-mood:hover,
.diary-mood.selected {
  border-color: color-mix(in srgb, var(--mood-tone) 50%, var(--color-border));
  background: color-mix(in srgb, var(--mood-tone) 9%, transparent);
  color: var(--color-ink-2);
}
.diary-selected-mood {
  margin-left: 4px;
  color: var(--color-ink-3);
  font-size: 0.56rem;
}
.diary-writing {
  min-height: 350px;
  flex: 1;
  display: flex;
  flex-direction: column;
}
.diary-format-bar {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 6px 0;
  border-bottom: 1px dashed var(--color-line);
}
.diary-format-bar button {
  min-width: 27px;
  height: 24px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--color-ink-3);
  font: inherit;
  font-size: 0.6rem;
  cursor: pointer;
}
.diary-format-bar button:hover {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.diary-content-input {
  width: 100%;
  min-height: 390px;
  flex: 1;
  resize: none;
  border: 0;
  outline: none;
  padding: 17px 0;
  background: transparent;
  color: var(--color-ink);
  font-family: Georgia, 'Songti SC', serif;
  font-size: 1rem;
  line-height: 1.95;
}
.diary-content-input::placeholder { color: var(--color-ink-3); opacity: 0.68; }
.diary-preview {
  min-height: 390px;
  flex: 1;
  padding: 22px 0;
  font-family: Georgia, 'Songti SC', serif;
  font-size: 1rem;
  line-height: 1.95;
}
.diary-preview :deep(h1) { margin: 1em 0 0.45em; font-size: 1.55em; }
.diary-preview :deep(h2) { margin: 1em 0 0.4em; font-size: 1.28em; }
.diary-preview :deep(h3) { margin: 0.9em 0 0.35em; font-size: 1.12em; }
.diary-preview :deep(p) { margin: 0.65em 0; }
.diary-preview :deep(blockquote) {
  margin: 1em 0;
  padding: 8px 14px;
  border-left: 3px solid var(--color-coral);
  background: color-mix(in srgb, var(--color-coral) 6%, transparent);
  color: var(--color-ink-2);
}
.diary-preview :deep(ul),
.diary-preview :deep(ol) { margin: 0.7em 0; padding-left: 1.5em; }
.diary-preview :deep(code) {
  padding: 1px 4px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--color-ink) 7%, transparent);
  font-family: var(--font-mono);
  font-size: 0.85em;
}
.diary-preview :deep(pre) {
  overflow-x: auto;
  margin: 1em 0;
  padding: 12px 14px;
  border-radius: 8px;
  background: color-mix(in srgb, var(--color-ink) 6%, transparent);
}
.diary-preview :deep(hr) { margin: 1.2em 0; border: 0; border-top: 1px solid var(--color-line); }
.diary-preview :deep(.preview-empty) { color: var(--color-ink-3); }
.diary-paper-footer {
  display: flex;
  align-items: center;
  gap: 14px;
  padding-top: 11px;
  border-top: 1px solid var(--color-line);
  color: var(--color-ink-3);
  font-size: 0.58rem;
}
.diary-paper-footer span:nth-child(2) { font-size: 0.75rem; }
.diary-paper-footer button {
  margin-left: auto;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-primary-hover);
  font: inherit;
  font-size: 0.6rem;
  cursor: pointer;
}
.diary-paper-footer .diary-delete-button { color: var(--color-danger); }

.diary-insights {
  min-width: 0;
  overflow-y: auto;
  padding: 12px;
  border-left: 1px solid var(--color-border);
  background: color-mix(in srgb, var(--color-paper) 72%, var(--color-bg));
}
.diary-card {
  margin-bottom: 9px;
  padding: 12px;
  border: 1px solid var(--color-line);
  border-radius: 11px;
  background: var(--color-surface);
  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.025);
}
.diary-calendar-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 7px;
}
.diary-calendar-head strong { font-size: 0.7rem; font-weight: 650; }
.diary-calendar-head button {
  width: 25px;
  height: 25px;
  border: 0;
  border-radius: 50%;
  background: transparent;
  color: var(--color-ink-2);
  font-size: 1rem;
  cursor: pointer;
}
.diary-calendar-head button:hover { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.diary-calendar-weekdays,
.diary-calendar-grid {
  display: grid;
  grid-template-columns: repeat(7, 1fr);
  gap: 2px;
}
.diary-calendar-weekdays span {
  padding: 3px 0 5px;
  color: var(--color-ink-3);
  text-align: center;
  font-size: 0.5rem;
}
.diary-calendar-day {
  position: relative;
  aspect-ratio: 1;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--color-ink-2);
  font: inherit;
  font-size: 0.61rem;
  cursor: pointer;
}
.diary-calendar-day:hover { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.diary-calendar-day.muted { opacity: 0.26; }
.diary-calendar-day.future { opacity: 0.23; cursor: default; }
.diary-calendar-day.today { color: var(--color-coral); font-weight: 700; }
.diary-calendar-day.selected {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.diary-calendar-day i {
  position: absolute;
  left: 50%;
  bottom: 2px;
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: var(--color-coral);
  transform: translateX(-50%);
}
.diary-month-summary {
  display: flex;
  justify-content: space-between;
  margin-top: 7px;
  padding-top: 7px;
  border-top: 1px solid var(--color-line);
  color: var(--color-ink-3);
  font-size: 0.55rem;
}
.diary-month-summary b { color: var(--color-ink); font-size: 0.63rem; }
.diary-stats {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 1px;
  margin-top: 8px;
  overflow: hidden;
  border: 1px solid var(--color-line);
  border-radius: 8px;
  background: var(--color-line);
}
.diary-stats div {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px;
  background: var(--color-surface);
}
.diary-stats strong { font-family: Georgia, serif; font-size: 1.1rem; font-weight: 500; }
.diary-stats span { color: var(--color-ink-3); font-size: 0.52rem; }
.diary-details-card { display: flex; flex-direction: column; gap: 9px; }
.diary-detail-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  color: var(--color-ink-3);
  font-size: 0.55rem;
}
.diary-detail-field > input {
  height: 30px;
  padding: 0 7px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  outline: none;
  background: var(--color-bg);
  color: var(--color-ink);
  font: inherit;
  font-size: 0.62rem;
}
.diary-detail-field > input:focus { border-color: var(--color-primary); }
.diary-weather-row { display: flex; gap: 4px; }
.diary-weather-row button {
  width: 27px;
  height: 27px;
  border: 1px solid transparent;
  border-radius: 50%;
  background: transparent;
  font-size: 0.8rem;
  cursor: pointer;
}
.diary-weather-row button:hover,
.diary-weather-row button.active {
  border-color: color-mix(in srgb, var(--color-primary) 45%, var(--color-border));
  background: var(--color-primary-soft);
}
.diary-tag-preview {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
.diary-tag-preview span {
  padding: 2px 6px;
  border-radius: 999px;
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
  font-size: 0.54rem;
}
.diary-prompt-card > p:not(.diary-card-label) {
  margin: 8px 0 9px;
  color: var(--color-ink-2);
  font-family: Georgia, 'Songti SC', serif;
  font-size: 0.76rem;
  line-height: 1.65;
}
.diary-prompt-card > button {
  padding: 4px 7px;
  border: 0;
  border-radius: 6px;
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
  font: inherit;
  font-size: 0.56rem;
  cursor: pointer;
}
.diary-memory-card { display: flex; flex-direction: column; gap: 6px; }
.diary-memory-card > button {
  display: grid;
  grid-template-columns: 29px 1fr;
  gap: 2px 6px;
  padding: 6px;
  border: 0;
  border-radius: 7px;
  background: var(--color-bg);
  color: inherit;
  text-align: left;
  cursor: pointer;
}
.diary-memory-card > button:hover { background: var(--color-primary-soft); }
.diary-memory-card > button span {
  grid-row: 1 / 3;
  color: var(--color-coral);
  font-family: Georgia, serif;
  font-size: 0.68rem;
}
.diary-memory-card > button b {
  overflow: hidden;
  font-size: 0.61rem;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.diary-memory-card > button small {
  overflow: hidden;
  color: var(--color-ink-3);
  font-size: 0.52rem;
  white-space: nowrap;
  text-overflow: ellipsis;
}

@media (max-width: 1240px) {
  .diary-page { --diary-library-width: 276px; --diary-insights-width: 272px; }
  .diary-paper-stage { padding-left: 18px; padding-right: 18px; }
}
@media (max-width: 1050px) {
  .diary-page { grid-template-columns: var(--diary-library-width) minmax(0, 1fr); }
  .diary-insights { display: none; }
}
@media (max-width: 760px) {
  .diary-page { --diary-library-width: 230px; }
  .diary-library-header { padding: 16px 12px 10px; }
  .diary-library-header h1 { font-size: 1.5rem; }
  .diary-editor-actions > button:nth-of-type(1) { display: none; }
  .diary-paper-stage { padding: 10px 9px 20px; }
  .diary-paper { min-height: calc(100vh - 100px); padding: 23px 20px 17px; }
  .diary-mood small { display: none; }
  .diary-save-state { display: none; }
}
@media (max-width: 620px) {
  .diary-page { position: relative; display: block; }
  .diary-library {
    position: absolute;
    top: 0;
    left: 0;
    z-index: 48;
    width: min(304px, 88vw);
    height: 100%;
    box-shadow: 18px 0 45px rgba(20, 24, 30, 0.16);
    transform: translateX(-105%);
    transition: transform 0.24s ease;
  }
  .diary-page.mobile-library-open .diary-library { transform: translateX(0); }
  .diary-mobile-library-button {
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }
  .diary-editor { height: 100%; }
  .diary-editor-bar { height: 46px; padding: 0 10px; }
  .diary-date-line > span { max-width: 130px; }
}

@media (max-width: 900px) {
  .diary-page {
    position: relative;
    display: block;
    overflow: hidden;
    background: var(--color-bg);
  }

  .diary-library,
  .diary-insights {
    position: absolute;
    z-index: 48;
    top: 0;
    bottom: calc(78px + env(safe-area-inset-bottom));
    width: min(340px, 88vw);
    height: auto;
    display: flex;
    overflow-y: auto;
    opacity: 0;
    pointer-events: none;
    transition: clip-path 260ms cubic-bezier(0.22, 1, 0.36, 1), opacity 160ms ease;
  }

  .diary-library {
    left: 0;
    border-right: 1px solid var(--color-border);
    box-shadow: 18px 0 50px rgba(15, 23, 42, 0.2);
    clip-path: inset(0 100% 0 0);
    transform: none;
  }

  .diary-page.mobile-library-open .diary-library {
    opacity: 1;
    pointer-events: auto;
    clip-path: inset(0);
    transform: translateX(0);
  }

  .diary-insights {
    right: 0;
    display: flex;
    flex-direction: column;
    padding: 12px;
    border-left: 1px solid var(--color-border);
    box-shadow: -18px 0 50px rgba(15, 23, 42, 0.2);
    clip-path: inset(0 0 0 100%);
    transform: none;
  }

  .diary-page.mobile-insights-open .diary-insights {
    opacity: 1;
    pointer-events: auto;
    clip-path: inset(0);
    transform: translateX(0);
  }

  .diary-library-header {
    padding: calc(16px + env(safe-area-inset-top)) 12px 10px;
  }

  .diary-library-footer {
    padding-bottom: calc(11px + env(safe-area-inset-bottom));
  }

  .diary-mobile-library-button {
    width: 40px;
    height: 40px;
    display: inline-grid;
    place-items: center;
    flex: 0 0 40px;
    border: 0;
    background: var(--fill-secondary, var(--color-surface-soft));
    color: var(--color-primary);
    font-size: 1rem;
  }

  .diary-editor {
    width: 100%;
    height: 100%;
  }

  .diary-mobile-titlebar {
    flex: 0 0 auto;
    display: flex;
    align-items: flex-end;
    justify-content: space-between;
    padding: calc(20px + env(safe-area-inset-top)) 16px 12px;
  }

  .diary-mobile-titlebar > div {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 5px;
  }

  .diary-mobile-titlebar > div > span {
    color: var(--color-primary);
    font: 720 0.72rem/1.2 var(--font-mono);
    letter-spacing: 0.045em;
  }

  .diary-mobile-titlebar h1 {
    margin: 0;
    color: var(--color-ink);
    font-family: var(--font-display);
    font-size: 2.125rem;
    font-weight: 760;
    letter-spacing: -0.035em;
    line-height: 1.05;
  }

  .diary-editor-bar {
    position: relative;
    z-index: 35;
    min-height: 48px;
    padding: 0 10px;
  }

  .diary-date-line {
    min-width: 0;
    flex: 1;
    gap: 4px;
  }

  .diary-date-line > span {
    max-width: none;
  }

  .diary-date-line button:not(.diary-mobile-library-button) {
    width: 38px;
    min-width: 38px;
    height: 40px;
  }

  .diary-editor-actions {
    position: relative;
    flex: 0 0 auto;
  }

  .diary-editor-actions > button:not(.diary-mobile-more-button) {
    display: none;
  }

  .diary-save-state {
    display: none;
  }

  .diary-mobile-more-button {
    width: 44px;
    height: 44px;
    display: grid;
    place-items: center;
    padding: 0;
    border: 0;
    border-radius: 12px;
    background: var(--fill-secondary, var(--color-surface-soft));
    color: var(--color-ink-2);
    font-size: 1.15rem;
  }

  .diary-mobile-actions-menu {
    position: fixed;
    z-index: 60;
    top: calc(64px + env(safe-area-inset-top));
    right: 10px;
    width: 196px;
    display: flex;
    flex-direction: column;
    gap: 2px;
    padding: 6px;
    border: 1px solid color-mix(in srgb, var(--color-border) 72%, transparent);
    border-radius: 15px;
    background: color-mix(in srgb, var(--color-surface) 94%, transparent);
    box-shadow: 0 18px 50px rgba(15, 23, 42, 0.2);
    -webkit-backdrop-filter: blur(24px) saturate(160%);
    backdrop-filter: blur(24px) saturate(160%);
  }

  .diary-mobile-actions-menu button {
    min-height: 44px;
    padding: 0 12px;
    border: 0;
    border-radius: 10px;
    background: transparent;
    color: var(--color-ink);
    font: 540 0.82rem var(--font-family);
    text-align: left;
  }

  .diary-mobile-actions-menu button:active {
    background: var(--fill-secondary, var(--color-surface-soft));
  }

  .diary-mobile-backdrop {
    position: absolute;
    z-index: 30;
    inset: 0;
    display: block;
    border: 0;
    background: rgba(0, 0, 0, 0.24);
    -webkit-backdrop-filter: blur(5px);
    backdrop-filter: blur(5px);
  }

  .diary-paper-stage {
    padding: 10px 10px calc(94px + env(safe-area-inset-bottom));
    background: var(--color-bg);
  }

  .diary-paper {
    width: 100%;
    min-height: calc(100dvh - 220px);
    padding: 22px 18px 16px;
    border-radius: 20px;
    box-shadow: 0 1px 2px rgba(15, 23, 42, 0.025), 0 12px 34px rgba(15, 23, 42, 0.06);
  }

  .diary-title-row {
    gap: 8px;
    padding-bottom: 11px;
  }

  .diary-title-row input {
    font-size: 1.85rem;
    line-height: 1.15;
  }

  .diary-favorite-button {
    width: 44px;
    height: 44px;
    flex: 0 0 44px;
  }

  .diary-mood-row {
    gap: 6px;
    flex-wrap: nowrap;
    overflow-x: auto;
    padding: 9px 0 6px;
    scrollbar-width: none;
  }

  .diary-mood-row::-webkit-scrollbar {
    display: none;
  }

  .diary-mood {
    min-width: 44px;
    height: 44px;
    flex: 0 0 44px;
    justify-content: center;
    padding: 0;
    border-radius: 14px;
  }

  .diary-mood small,
  .diary-selected-mood {
    display: none;
  }

  .diary-writing {
    min-height: 56dvh;
  }

  .diary-format-bar {
    overflow-x: auto;
    padding: 7px 0;
    scrollbar-width: none;
  }

  .diary-format-bar::-webkit-scrollbar {
    display: none;
  }

  .diary-format-bar button {
    min-width: 42px;
    height: 42px;
    flex: 0 0 42px;
    border-radius: 11px;
  }

  .diary-content-input {
    min-height: 54dvh;
    padding: 16px 0;
    font-size: 1rem;
    line-height: 1.78;
  }

  .diary-preview {
    min-height: 54dvh;
    font-size: 1rem;
    line-height: 1.78;
  }

  .diary-paper-footer {
    min-height: 44px;
    gap: 8px;
    flex-wrap: wrap;
  }

  .diary-paper-footer button {
    min-height: 38px;
    padding-inline: 10px;
  }

  .diary-insights .diary-card:last-child {
    margin-bottom: calc(12px + env(safe-area-inset-bottom));
  }

  .diary-insights .diary-calendar-day {
    min-height: 38px;
  }
}

@media (prefers-reduced-transparency: reduce), (prefers-contrast: more) {
  .diary-mobile-actions-menu {
    background: var(--color-surface);
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .diary-save-state.saving i { animation: none; }
}
</style>
