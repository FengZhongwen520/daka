<script setup lang="ts">
import { computed, inject, onMounted, onUnmounted, ref, watch, type Ref } from 'vue'
import {
  activePage,
  closeMobileSidebar,
  mobileSidebarOpen,
  openDiaryPage,
  openSettingsPage,
  openTodoPage,
  openWorkspace,
  selectProject,
  selectedProjectId,
  weatherWallpaper,
} from '../store'
import { deleteProject, getProjects, updateProject } from '../db'
import { handleExport, handleImport } from '../utils/io'
import { refreshWeather } from '../utils/weather'
import type { Project } from '../types'
import SidebarIcon from './common/SidebarIcon.vue'
import { askConfirm, notify } from '../utils/feedback'
import { getItem, storageMode } from '../storage'

const openAddModal = inject<() => void>('openAddModal')!
const showModal = inject<Ref<boolean>>('showModal')!
const MAX_PROJECTS = 3
const projects = ref<Project[]>([])
const fileInput = ref<HTMLInputElement>()
const collapsed = ref(true)
const activeModule = ref('')
let weatherTimer: ReturnType<typeof setInterval> | null = null
let wasNarrowViewport = false

const currentProject = computed(() => projects.value.find(project => project.id === selectedProjectId.value))
const menuVisible = computed(() => mobileSidebarOpen.value || !collapsed.value)

async function loadProjects() {
  projects.value = await getProjects()
  if (projects.value.length === 0) collapsed.value = false
  const saved = getItem('last-project')
  const lastId = saved ? parseInt(saved) : 0
  if (lastId && projects.value.some(project => project.id === lastId)) {
    selectProject(lastId)
  } else if (!selectedProjectId.value && projects.value.length > 0) {
    selectProject(projects.value[0].id!)
  }
}

function toggleModule(name: string) {
  activeModule.value = activeModule.value === name ? '' : name
}

function closeOnMobile() {
  if (window.innerWidth <= 900) closeMobileSidebar()
}

function navigateToProject(id: number) {
  selectProject(id)
  activeModule.value = ''
  openWorkspace()
  closeOnMobile()
}

function openTodoNavigation() {
  openTodoPage()
  activeModule.value = ''
  closeOnMobile()
}

function openDiaryNavigation() {
  openDiaryPage()
  activeModule.value = ''
  closeOnMobile()
}

function openSettingsNavigation() {
  openSettingsPage()
  activeModule.value = ''
  closeOnMobile()
}

function returnToWorkspace() {
  openWorkspace()
  activeModule.value = ''
  closeOnMobile()
}

function onAddClick() {
  if (projects.value.length >= MAX_PROJECTS) {
    notify(`最多只能创建 ${MAX_PROJECTS} 个项目`, 'warning')
    return
  }
  openAddModal()
}

async function onDelete(id: number, event: Event) {
  event.stopPropagation()
  const confirmed = await askConfirm(
    '确定删除？相关打卡数据也会清除。',
    '删除项目',
    { confirmText: '删除', danger: true },
  )
  if (!confirmed) return
  await deleteProject(id)
  if (selectedProjectId.value === id) selectedProjectId.value = null
  await loadProjects()
  if (!selectedProjectId.value && projects.value.length > 0) selectProject(projects.value[0].id!)
}

function editProjectName(project: Project) {
  const name = prompt('输入新名称：', project.name)
  if (!name?.trim()) return
  updateProject(project.id!, { name: name.trim() })
  void loadProjects()
}

function onImportClick() {
  fileInput.value?.click()
}

async function onFileChange(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  try {
    await handleImport(file)
    await loadProjects()
    if (projects.value.length > 0) selectProject(projects.value[0].id!)
    notify('导入成功', 'success')
  } catch (reason) {
    notify(reason instanceof Error ? reason.message : '导入失败', 'error')
  }
  if (fileInput.value) fileInput.value.value = ''
}

function projectAvatarStyle(project: Project) {
  return {
    color: project.color,
    background: `color-mix(in srgb, ${project.color} 16%, transparent)`,
    borderColor: `color-mix(in srgb, ${project.color} 28%, transparent)`,
  }
}

function onDocClick(event: MouseEvent) {
  const target = event.target as HTMLElement
  if (!target.closest('.menu-item-wrap') && !target.closest('.sidebar-bubble')) {
    activeModule.value = ''
  }
}

function onViewportResize() {
  const narrow = window.innerWidth <= 900
  if (narrow && !wasNarrowViewport) collapsed.value = true
  wasNarrowViewport = narrow
}

onMounted(() => {
  void loadProjects()
  if (weatherWallpaper.value) {
    const refresh = () => refreshWeather()
    const requestIdle = (window as Window & {
      requestIdleCallback?: (callback: () => void, options?: { timeout: number }) => number
    }).requestIdleCallback
    if (requestIdle) requestIdle(refresh, { timeout: 1800 })
    else window.setTimeout(refresh, 600)
  }
  weatherTimer = setInterval(() => {
    if (weatherWallpaper.value) refreshWeather(true)
  }, 10 * 60 * 1000)
  document.addEventListener('click', onDocClick)
  wasNarrowViewport = window.innerWidth <= 900
  window.addEventListener('resize', onViewportResize, { passive: true })
})

onUnmounted(() => {
  if (weatherTimer) clearInterval(weatherTimer)
  document.removeEventListener('click', onDocClick)
  window.removeEventListener('resize', onViewportResize)
})

watch(showModal, async (visible) => {
  if (!visible) await loadProjects()
})
</script>

<template>
  <aside
    class="app-sidebar"
    :class="{ collapsed: collapsed && !mobileSidebarOpen, 'is-mobile-open': mobileSidebarOpen }"
  >
    <div class="sidebar-brand" aria-label="页巢">
      <span class="brand-mark" aria-hidden="true">
        <img src="/yechao-icon.png" alt="" />
      </span>
      <span class="brand-copy">
        <span class="brand-word">页巢</span>
        <span class="brand-tagline">PAGE NEST</span>
      </span>
    </div>

    <div v-show="menuVisible" class="sidebar-menu">
      <div class="sidebar-section-label">当前项目</div>
      <div class="sidebar-project-group">
        <button
          v-if="currentProject"
          type="button"
          class="sidebar-current-project"
          title="返回工作台"
          @click="returnToWorkspace"
        >
          <span class="project-avatar" :style="projectAvatarStyle(currentProject)">
            {{ currentProject.name.charAt(0).toUpperCase() }}
          </span>
          <span class="project-name">{{ currentProject.name }}</span>
          <span class="current-project-arrow" aria-hidden="true">↗</span>
        </button>

        <div class="menu-item-wrap project-switch-wrap">
          <button
            type="button"
            class="sidebar-menu-item project-switch-button"
            :class="{ active: activeModule === 'projects' }"
            @click="toggleModule('projects')"
          >
            <span class="menu-icon"><SidebarIcon name="projects" /></span>
            <span class="menu-label">项目</span>
            <span class="project-switch-chevron" aria-hidden="true">⌄</span>
          </button>
          <div v-if="activeModule === 'projects'" class="sidebar-bubble projects-bubble">
            <div class="project-bubble-head">
              <strong>项目</strong>
              <span>{{ projects.length }} / {{ MAX_PROJECTS }}</span>
            </div>
            <div class="project-list">
              <div
                v-for="project in projects"
                :key="project.id"
                class="project-row"
                :class="{ active: selectedProjectId === project.id }"
              >
                <button
                  type="button"
                  class="project-main"
                  @click="navigateToProject(project.id!)"
                >
                  <span class="project-avatar small" :style="projectAvatarStyle(project)">
                    {{ project.name.charAt(0).toUpperCase() }}
                  </span>
                  <span class="project-name-text">{{ project.name }}</span>
                  <span v-if="selectedProjectId === project.id" class="project-current-mark" aria-label="当前项目">✓</span>
                </button>
                <div class="project-actions">
                  <button type="button" class="project-icon-action" title="重命名项目" aria-label="重命名项目" @click.stop="editProjectName(project)">✎</button>
                  <button type="button" class="project-icon-action delete" title="删除项目" aria-label="删除项目" @click.stop="onDelete(project.id!, $event)">✕</button>
                </div>
              </div>
              <div v-if="projects.length === 0" class="bubble-empty">暂无项目</div>
            </div>
            <button
              type="button"
              class="sidebar-button"
              :disabled="projects.length >= MAX_PROJECTS"
              @click="onAddClick"
            >
              {{ projects.length >= MAX_PROJECTS ? '项目已满' : `新增项目 (${projects.length}/${MAX_PROJECTS})` }}
            </button>
            <div class="bubble-actions">
              <button type="button" @click="handleExport">导出</button>
              <button type="button" @click="onImportClick">导入</button>
            </div>
            <input ref="fileInput" type="file" accept=".json" hidden @change="onFileChange" />
          </div>
        </div>
      </div>

      <div class="sidebar-section-label workspace-label">工作台</div>
      <div class="sidebar-nav-card">
        <div class="menu-item-wrap sidebar-page-link">
          <button
            type="button"
            class="sidebar-menu-item"
            :class="{ active: activePage === 'todo' }"
            @click="openTodoNavigation"
          >
            <span class="menu-icon"><SidebarIcon name="todo" /></span>
            <span class="menu-label">待办</span>
            <span class="theme-current">规划</span>
          </button>
        </div>
        <div class="menu-item-wrap sidebar-page-link">
          <button
            type="button"
            class="sidebar-menu-item"
            :class="{ active: activePage === 'diary' }"
            @click="openDiaryNavigation"
          >
            <span class="menu-icon"><SidebarIcon name="diary" /></span>
            <span class="menu-label">日记</span>
            <span class="theme-current">记录</span>
          </button>
        </div>
      </div>

      <div class="sidebar-menu-spacer" />

      <div class="sidebar-section-label">系统</div>
      <div class="sidebar-nav-card settings-nav-card">
        <button
          type="button"
          class="sidebar-menu-item settings-menu-item"
          :class="{ active: activePage === 'settings' }"
          @click="openSettingsNavigation"
        >
          <span class="menu-icon"><SidebarIcon name="settings" /></span>
          <span class="menu-label">设置</span>
          <span class="theme-current">{{ storageMode === 'cloud' ? '云端' : '本地' }}</span>
        </button>
      </div>
    </div>

    <button
      type="button"
      class="sidebar-collapse-btn"
      :title="collapsed ? '展开侧边栏' : '收起侧边栏'"
      @click="collapsed = !collapsed"
    >
      <SidebarIcon :name="collapsed ? 'chevron-right' : 'chevron-left'" />
    </button>
  </aside>
</template>

<style scoped>
.app-sidebar {
  width: var(--sidebar-width);
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  position: relative;
  overflow: visible;
  border-right: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  transition: width 220ms ease;
}
.app-sidebar.collapsed {
  width: 22px;
  border-right: 0;
  background: transparent;
}
.sidebar-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px 12px 13px;
  flex-shrink: 0;
}
.app-sidebar.collapsed .sidebar-brand { display: none; }
.brand-mark {
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  flex: 0 0 38px;
}
.brand-mark img { width: 100%; height: 100%; object-fit: contain; }
.brand-copy { min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.brand-word {
  font-size: 1.18rem;
  font-weight: 790;
  letter-spacing: -0.065em;
  line-height: 0.88;
}
.brand-tagline {
  color: var(--color-ink-3);
  font-size: 0.47rem;
  font-weight: 720;
  letter-spacing: 0.13em;
}
.sidebar-menu {
  min-height: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px;
}
.sidebar-menu-spacer { flex: 1; }
.sidebar-project-group {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-bottom: 9px;
  padding: 5px;
  border-radius: 13px;
  background: color-mix(in srgb, var(--color-surface) 72%, transparent);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.035);
}
.sidebar-current-project {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 11px 12px;
  margin-bottom: 0;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: background 160ms ease;
}
.sidebar-current-project:hover { background: var(--color-primary-soft); }
.project-avatar {
  width: 22px;
  height: 22px;
  flex: 0 0 22px;
  display: grid;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 7px;
  font-size: 0.56rem;
  font-weight: 750;
}
.project-avatar.small { width: 20px; height: 20px; flex-basis: 20px; }
.project-name {
  min-width: 0;
  flex: 1;
  overflow: hidden;
  font-size: 0.75rem;
  font-weight: 550;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.current-project-arrow { color: var(--color-ink-3); font-size: 0.65rem; }
.menu-item-wrap { position: relative; }
.project-switch-wrap { width: 100%; }
.project-switch-button {
  min-height: 36px;
  padding: 6px 8px;
  border-radius: 9px;
}
.project-switch-button .menu-label { font-size: 0.76rem; }
.project-switch-chevron {
  margin-left: auto;
  color: var(--color-ink-3);
  font-size: 0.78rem;
  transition: transform 160ms ease;
}
.project-switch-button.active .project-switch-chevron { transform: rotate(180deg); }
.sidebar-page-link { margin-top: 1px; }
.sidebar-menu-item {
  width: 100%;
  min-height: 41px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 12px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: background 160ms ease, color 160ms ease, transform 100ms ease;
}
.sidebar-menu-item:hover { background: color-mix(in srgb, var(--color-ink) 4%, transparent); }
.sidebar-menu-item:active { transform: scale(0.985); }
.sidebar-menu-item.active { background: var(--color-primary-soft); }
.menu-icon {
  width: 22px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
  color: var(--color-ink-3);
}
.sidebar-menu-item:hover .menu-icon,
.sidebar-menu-item.active .menu-icon { color: var(--color-primary); }
.menu-label { color: var(--color-ink-2); font-size: 0.8rem; font-weight: 620; }
.theme-current {
  margin-left: auto;
  color: var(--color-ink-3);
  font-size: 0.61rem;
  white-space: nowrap;
}
.settings-menu-item { margin-top: 4px; }
.sidebar-bubble {
  position: absolute;
  z-index: 100;
  top: 0;
  left: calc(100% + 8px);
  width: 276px;
  max-height: calc(100vh - 24px);
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 13px;
  overflow-y: auto;
  border: 1px solid var(--color-border);
  border-radius: 12px;
  background: var(--color-surface);
  box-shadow: var(--shadow-pop);
}
.projects-bubble { width: 248px; }
.bubble-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 9px;
  border-bottom: 1px solid var(--color-border);
}
.bubble-head > div { min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.bubble-head strong { font-size: 0.76rem; }
.bubble-head small { color: var(--color-ink-3); font-size: 0.57rem; line-height: 1.4; }
.bubble-status {
  flex-shrink: 0;
  padding: 3px 6px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--color-ink) 6%, transparent);
  color: var(--color-ink-3);
  font-size: 0.5rem;
  font-weight: 650;
}
.bubble-status.good { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.mcp-endpoint {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 5px 8px;
  padding: 9px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  background: color-mix(in srgb, var(--color-ink) 2.5%, transparent);
}
.mcp-endpoint > span { grid-column: 1 / -1; color: var(--color-ink-3); font-size: 0.54rem; font-weight: 650; }
.mcp-endpoint code { overflow-wrap: anywhere; color: var(--color-ink-2); font: 0.58rem/1.45 var(--font-mono); }
.mcp-endpoint button {
  align-self: center;
  height: 27px;
  padding: 0 8px;
  border: 0;
  border-radius: 6px;
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
  cursor: pointer;
  font: 650 0.56rem var(--font-family);
}
.bubble-note {
  padding: 7px 8px;
  border-radius: 7px;
  background: color-mix(in srgb, var(--status-idle) 8%, transparent);
  color: var(--color-ink-2);
  font-size: 0.56rem;
  line-height: 1.5;
}
.bubble-note code { font-family: var(--font-mono); font-size: 0.53rem; }
.mcp-tools { display: flex; flex-direction: column; gap: 2px; }
.mcp-tools strong { margin-bottom: 3px; color: var(--color-ink-2); font-size: 0.61rem; }
.mcp-tools > span {
  padding: 4px 6px;
  border-radius: 5px;
  color: var(--color-ink-3);
  font: 0.54rem/1.4 var(--font-mono);
}
.mcp-tools > span:nth-child(even) { background: color-mix(in srgb, var(--color-ink) 2.5%, transparent); }
.project-list { display: flex; flex-direction: column; gap: 2px; max-height: 170px; overflow-y: auto; }
.project-row {
  display: flex;
  align-items: center;
  border-radius: 7px;
  transition: background 140ms ease;
}
.project-row:hover { background: color-mix(in srgb, var(--color-ink) 4%, transparent); }
.project-row.active { background: var(--color-primary-soft); }
.project-main {
  min-width: 0;
  min-height: 36px;
  flex: 1;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 4px 7px;
  border: 0;
  background: transparent;
  color: var(--color-ink-2);
  cursor: pointer;
  font: 600 0.7rem var(--font-family);
  text-align: left;
}
.project-main > span:last-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.project-icon-action {
  width: 24px;
  height: 24px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  opacity: 0;
}
.project-row:hover .project-icon-action { opacity: 1; }
.project-icon-action:hover { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.project-icon-action.delete:hover { background: color-mix(in srgb, var(--color-danger) 8%, transparent); color: var(--color-danger); }
.bubble-empty { padding: 12px; color: var(--color-ink-3); font-size: 0.65rem; text-align: center; }
.sidebar-button {
  width: 100%;
  min-height: 32px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 640 0.61rem var(--font-family);
}
.sidebar-button:hover { border-color: var(--color-primary); color: var(--color-primary-hover); }
.sidebar-button:disabled { opacity: 0.5; cursor: not-allowed; }
.bubble-actions { display: grid; grid-template-columns: 1fr 1fr; gap: 6px; }
.bubble-actions button {
  min-height: 29px;
  border: 0;
  border-radius: 6px;
  background: color-mix(in srgb, var(--color-ink) 4%, transparent);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 600 0.6rem var(--font-family);
}
.bubble-actions button:hover { background: var(--color-primary-soft); color: var(--color-primary-hover); }

/* iOS grouped project picker */
.projects-bubble {
  width: 312px;
  gap: 0;
  padding: 0;
  overflow: hidden;
  border: 0;
  border-radius: 18px;
  background: var(--color-surface);
  box-shadow: 0 18px 46px rgba(15, 23, 42, 0.2);
}
.project-bubble-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 13px 14px 10px;
  border-bottom: 1px solid var(--color-line);
}
.project-bubble-head strong {
  color: var(--color-ink);
  font: 650 1rem var(--font-family);
}
.project-bubble-head span {
  padding: 3px 7px;
  border-radius: 999px;
  background: var(--color-surface-soft);
  color: var(--color-ink-3);
  font: 560 0.7rem var(--font-family);
}
.projects-bubble .project-list {
  gap: 2px;
  max-height: 280px;
  padding: 6px;
}
.project-row {
  position: relative;
  min-height: 50px;
  gap: 5px;
  padding: 2px 7px 2px 3px;
  border-radius: 11px;
}
.project-row + .project-row::before {
  content: "";
  position: absolute;
  top: 0;
  right: 10px;
  left: 48px;
  height: 1px;
  background: var(--color-line);
}
.project-row:hover { background: color-mix(in srgb, var(--color-ink) 4%, transparent); }
.project-row.active {
  background: var(--color-primary-soft);
}
.project-row.active::before,
.project-row.active + .project-row::before {
  opacity: 0;
}
.project-main {
  min-height: 48px;
  gap: 9px;
  padding: 5px 3px 5px 6px;
  color: var(--color-ink);
  font: 540 0.9rem var(--font-family);
}
.project-main .project-avatar.small {
  width: 28px;
  height: 28px;
  flex-basis: 28px;
  border-radius: 9px;
  font-size: 0.72rem;
}
.project-name-text {
  min-width: 0;
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.project-current-mark {
  margin-left: auto;
  margin-right: 3px;
  color: var(--color-primary-hover);
  font-size: 0.78rem;
  font-weight: 700;
}
.project-actions {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex-shrink: 0;
}
.project-icon-action {
  width: 32px;
  height: 32px;
  flex: 0 0 32px;
  border-radius: 50%;
  background: var(--ios-fill, color-mix(in srgb, var(--color-ink) 5%, transparent));
  color: var(--color-ink-2);
  opacity: 0.74;
  font-size: 0.72rem;
}
.project-row:hover .project-icon-action { opacity: 1; }
.project-icon-action:hover {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.project-icon-action.delete:hover {
  background: color-mix(in srgb, var(--color-danger) 10%, transparent);
}
.projects-bubble .bubble-empty {
  padding: 20px 12px;
  font-size: 0.76rem;
}
.projects-bubble .sidebar-button {
  width: calc(100% - 18px);
  min-height: 42px;
  margin: 7px 9px 8px;
  border: 0;
  border-radius: 999px;
  background: var(--color-primary);
  color: #07372E;
  font: 630 0.78rem var(--font-family);
}
.projects-bubble .sidebar-button:hover {
  background: var(--color-primary-hover);
  color: #FFFFFF;
}
.projects-bubble .sidebar-button:disabled {
  background: var(--color-surface-soft);
  color: var(--color-ink-3);
}
.projects-bubble .bubble-actions {
  grid-template-columns: 1fr 1fr;
  gap: 1px;
  margin-top: 1px;
  border-top: 1px solid var(--color-line);
}
.projects-bubble .bubble-actions button {
  min-height: 44px;
  border-radius: 0;
  background: transparent;
  color: var(--color-primary-hover);
  font: 560 0.8rem var(--font-family);
}
.projects-bubble .bubble-actions button + button {
  border-left: 1px solid var(--color-line);
}
.projects-bubble .bubble-actions button:hover {
  background: color-mix(in srgb, var(--color-primary) 7%, transparent);
}

/* iOS grouped sidebar */
.app-sidebar {
  --color-bg: #F2F2F7;
  --color-surface: #FFFFFF;
  --color-surface-soft: #F2F2F7;
  --color-border: #E5E5EA;
  --color-line: #D1D1D6;
  --color-ink: #000000;
  --color-ink-2: rgba(60, 60, 67, 0.68);
  --color-ink-3: #8E8E93;
  --ios-fill: rgba(118, 118, 128, 0.12);
  width: 232px;
  border-right: 0;
  background: var(--color-bg);
  font-family: -apple-system, BlinkMacSystemFont, "SF Pro Text", "PingFang SC", "Helvetica Neue", sans-serif;
}
html.dark .app-sidebar {
  --color-bg: #000000;
  --color-surface: #1C1C1E;
  --color-surface-soft: #000000;
  --color-border: #38383A;
  --color-line: #38383A;
  --color-ink: #FFFFFF;
  --color-ink-2: rgba(235, 235, 245, 0.64);
  --color-ink-3: #8E8E93;
  --ios-fill: rgba(118, 118, 128, 0.24);
}
.app-sidebar.collapsed { width: 22px; background: transparent; }
.sidebar-brand {
  gap: 11px;
  padding: 18px 16px 13px;
}
.brand-mark {
  width: 40px;
  height: 40px;
  flex-basis: 40px;
}
.brand-copy { gap: 2px; }
.brand-word {
  color: var(--color-ink);
  font-size: 1.28rem;
  font-weight: 720;
  letter-spacing: -0.035em;
}
.brand-tagline {
  color: var(--color-ink-3);
  font-size: 0.56rem;
  letter-spacing: 0.1em;
}
.sidebar-menu {
  gap: 0;
  padding: 4px 10px calc(10px + env(safe-area-inset-bottom));
}
.sidebar-section-label {
  padding: 0 12px 6px;
  color: var(--color-ink-3);
  font-size: 0.7rem;
  font-weight: 560;
  letter-spacing: 0.01em;
}
.workspace-label { margin-top: 14px; }
.sidebar-project-group,
.sidebar-nav-card {
  padding: 4px;
  border-radius: 15px;
  background: var(--color-surface);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03), 0 7px 22px rgba(15, 23, 42, 0.04);
}
.sidebar-project-group {
  gap: 1px;
  margin-bottom: 0;
}
.sidebar-current-project {
  min-height: 50px;
  padding: 8px 9px;
  border-radius: 11px;
}
.sidebar-current-project:hover { background: var(--ios-fill); }
.sidebar-current-project .project-avatar {
  width: 30px;
  height: 30px;
  flex-basis: 30px;
  border-radius: 9px;
  font-size: 0.72rem;
}
.project-name {
  color: var(--color-ink);
  font-size: 0.9rem;
  font-weight: 550;
}
.current-project-arrow { font-size: 0.8rem; }
.project-switch-button {
  min-height: 42px;
  padding: 6px 9px;
  border-radius: 10px;
}
.project-switch-button .menu-label { font-size: 0.84rem; font-weight: 520; }
.sidebar-nav-card { margin-bottom: 0; }
.sidebar-page-link { margin: 0; }
.sidebar-page-link + .sidebar-page-link {
  border-top: 1px solid color-mix(in srgb, var(--color-line) 72%, transparent);
}
.sidebar-menu-item {
  min-height: 48px;
  gap: 10px;
  padding: 7px 9px;
  border-radius: 11px;
}
.sidebar-menu-item:hover { background: var(--ios-fill); }
.sidebar-menu-item.active { background: var(--color-primary-soft); }
.sidebar-menu-item:active { transform: scale(0.985); }
.menu-icon {
  width: 30px;
  height: 30px;
  flex: 0 0 30px;
  border-radius: 9px;
  background: var(--ios-fill);
  color: var(--color-ink-2);
}
.menu-icon :deep(.sidebar-icon) { width: 17px; height: 17px; }
.sidebar-menu-item:hover .menu-icon { background: var(--ios-fill); color: var(--color-ink); }
.sidebar-menu-item.active .menu-icon {
  background: color-mix(in srgb, var(--color-primary) 11%, transparent);
  color: var(--color-primary-hover);
}
.menu-label { color: var(--color-ink); font-size: 0.9rem; font-weight: 520; }
.theme-current { color: var(--color-ink-3); font-size: 0.72rem; }
.project-switch-chevron { font-size: 0.84rem; }
.settings-menu-item { margin: 0; }
.settings-nav-card { padding: 4px; }
.sidebar-menu-spacer { min-height: 18px; }
.sidebar-collapse-btn {
  position: absolute;
  z-index: 10;
  top: 50%;
  right: 0;
  width: 16px;
  height: 52px;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0;
  border: 1px solid var(--color-border);
  border-right: 0;
  border-radius: 10px 0 0 10px;
  background: color-mix(in srgb, var(--color-surface) 92%, transparent);
  color: var(--color-ink-3);
  cursor: pointer;
  transform: translateY(-50%);
  box-shadow: -2px 0 8px rgba(15, 23, 42, 0.06);
}
.app-sidebar.collapsed .sidebar-collapse-btn {
  border-right: 1px solid var(--color-border);
  border-left: 0;
  border-radius: 0 10px 10px 0;
}
.sidebar-collapse-btn:hover { background: var(--color-surface); color: var(--color-primary); }
.sidebar-collapse-btn :deep(.sidebar-icon) { width: 12px; height: 12px; }
@media (max-width: 900px) {
  .app-sidebar {
    position: fixed;
    z-index: 500;
    inset: 0 auto 0 0;
    width: min(86vw, 320px);
    pointer-events: none;
    transform: translateX(-105%);
    transition: transform 260ms cubic-bezier(0.22, 1, 0.36, 1);
    box-shadow: 18px 0 50px rgba(15, 23, 42, 0.16);
  }
  .app-sidebar.collapsed {
    width: min(86vw, 320px);
    border-right: 0;
    background: transparent;
    box-shadow: none;
  }
  .app-sidebar.is-mobile-open,
  .app-sidebar.is-mobile-open.collapsed {
    width: min(86vw, 320px);
    pointer-events: auto;
    transform: translateX(0);
    background: var(--color-bg);
    box-shadow: 18px 0 54px rgba(15, 23, 42, 0.2);
  }
  .app-sidebar .sidebar-bubble {
    position: absolute;
    top: calc(100% + 6px);
    right: 10px;
    left: 10px;
    width: auto;
    max-height: min(64dvh, 520px);
  }
  .sidebar-brand { padding-top: calc(14px + env(safe-area-inset-top)); }
  .sidebar-menu { padding-bottom: calc(10px + env(safe-area-inset-bottom)); }
  .sidebar-menu-item { min-height: 46px; }
  .menu-label { font-size: 0.94rem; }
  .theme-current { font-size: 0.72rem; }
  .sidebar-current-project { min-height: 48px; }
  .sidebar-collapse-btn { display: none; }
  .project-main { min-height: 44px; }
  .project-icon-action { width: 36px; height: 36px; opacity: 0.72; }
}
html.dark .sidebar-menu-item:hover,
html.dark .project-row:hover { background: rgba(255, 255, 255, 0.06); }
</style>
