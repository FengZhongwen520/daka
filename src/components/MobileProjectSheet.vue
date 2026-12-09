<script setup lang="ts">
import { inject, nextTick, onMounted, onUnmounted, ref, type Ref, watch } from 'vue'
import { deleteProject, getProjects } from '../db'
import { selectProject, selectedProjectId } from '../store'
import type { Project } from '../types'
import { askConfirm, notify } from '../utils/feedback'

const props = defineProps<{
  modelValue: boolean
  dateLabel: string
  weatherLabel: string
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
}>()

const MAX_PROJECTS = 3
const projects = ref<Project[]>([])
const loading = ref(false)
const openAddModal = inject<() => void>('openAddModal')!
const showModal = inject<Ref<boolean>>('showModal')!
const modalMode = inject<Ref<'add' | 'edit'>>('modalMode')!
const editingProjectId = inject<Ref<number | null>>('editingProjectId')!
let pendingAdd = false
let existingProjectIds = new Set<number>()

function close() {
  emit('update:modelValue', false)
}

async function loadProjects() {
  loading.value = true
  try {
    projects.value = await getProjects()
  } finally {
    loading.value = false
  }
}

function avatarStyle(project: Project) {
  return {
    color: project.color,
    background: `color-mix(in srgb, ${project.color} 14%, transparent)`,
    borderColor: `color-mix(in srgb, ${project.color} 24%, transparent)`,
  }
}

function switchProject(project: Project) {
  if (project.id == null) return
  selectProject(project.id)
  close()
}

function addProject() {
  if (projects.value.length >= MAX_PROJECTS) {
    notify(`最多只能创建 ${MAX_PROJECTS} 个项目`, 'warning')
    return
  }
  existingProjectIds = new Set(
    projects.value
      .map(project => project.id)
      .filter((id): id is number => id != null),
  )
  pendingAdd = true
  close()
  openAddModal()
}

function editProject(project: Project) {
  if (project.id == null) return
  editingProjectId.value = project.id
  modalMode.value = 'edit'
  close()
  showModal.value = true
}

async function removeProject(project: Project) {
  if (project.id == null) return
  const confirmed = await askConfirm(
    `删除「${project.name}」？该项目的打卡、待办、日记等数据也会被清除。`,
    '删除项目',
    { confirmText: '删除', danger: true },
  )
  if (!confirmed) return

  const wasSelected = selectedProjectId.value === project.id
  await deleteProject(project.id)
  await loadProjects()
  if (wasSelected) {
    selectedProjectId.value = projects.value[0]?.id ?? null
    if (projects.value[0]?.id != null) selectProject(projects.value[0].id)
  }
  notify('项目已删除', 'success')
  if (projects.value.length === 0) close()
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && props.modelValue) close()
}

watch(() => props.modelValue, async (open) => {
  if (!open) {
    document.body.style.overflow = ''
    window.removeEventListener('keydown', onKeydown)
    return
  }
  document.body.style.overflow = 'hidden'
  window.addEventListener('keydown', onKeydown)
  await loadProjects()
  await nextTick()
})

watch(showModal, async (visible) => {
  if (visible || !pendingAdd) return
  pendingAdd = false
  await loadProjects()
  const added = projects.value.find(project => project.id != null && !existingProjectIds.has(project.id))
  if (added?.id != null) selectProject(added.id)
})

onMounted(loadProjects)
onUnmounted(() => {
  document.body.style.overflow = ''
  window.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <Teleport to="body">
    <Transition name="mobile-project-sheet">
      <div v-if="modelValue" class="mobile-project-backdrop" @mousedown.self="close">
        <section class="mobile-project-sheet" role="dialog" aria-modal="true" aria-label="项目管理">
          <div class="mobile-project-handle" aria-hidden="true" />
          <header class="mobile-project-head">
            <div>
              <span>PROJECTS</span>
              <h2>项目管理</h2>
              <p>{{ dateLabel }} · {{ weatherLabel }}</p>
            </div>
            <button type="button" aria-label="关闭项目管理" @click="close">×</button>
          </header>

          <div class="mobile-project-list">
            <div v-if="loading" class="mobile-project-loading">正在读取项目…</div>
            <div v-else-if="projects.length === 0" class="mobile-project-empty">
              <span>＋</span>
              <strong>还没有项目</strong>
              <p>先创建一个项目，再开始记录。</p>
            </div>
            <template v-else>
              <div
                v-for="project in projects"
                :key="project.id"
                class="mobile-project-row"
                :class="{ active: selectedProjectId === project.id }"
              >
                <button type="button" class="mobile-project-main" @click="switchProject(project)">
                  <span class="mobile-project-avatar" :style="avatarStyle(project)">
                    {{ project.icon }}
                  </span>
                  <span class="mobile-project-copy">
                    <strong>{{ project.name }}</strong>
                    <small>{{ selectedProjectId === project.id ? '当前项目' : '点击切换' }}</small>
                  </span>
                  <span v-if="selectedProjectId === project.id" class="mobile-project-current">✓</span>
                </button>
                <span class="mobile-project-row-actions">
                  <button type="button" aria-label="编辑项目" @click.stop="editProject(project)">✎</button>
                  <button type="button" class="danger" aria-label="删除项目" @click.stop="removeProject(project)">×</button>
                </span>
              </div>
            </template>
          </div>

          <footer class="mobile-project-footer">
            <button
              type="button"
              class="mobile-project-add"
              :disabled="projects.length >= MAX_PROJECTS"
              @click="addProject"
            >
              <span aria-hidden="true">＋</span>
              {{ projects.length >= MAX_PROJECTS ? '项目已满' : '新建项目' }}
              <small>{{ projects.length }} / {{ MAX_PROJECTS }}</small>
            </button>
            <p>项目之间的工作台布局和记录互相独立。</p>
          </footer>
        </section>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.mobile-project-backdrop {
  position: fixed;
  z-index: 3200;
  inset: 0;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  padding: 12px 12px calc(12px + env(safe-area-inset-bottom));
  background: rgba(0, 0, 0, 0.3);
  -webkit-backdrop-filter: blur(12px) saturate(120%);
  backdrop-filter: blur(12px) saturate(120%);
}

.mobile-project-sheet {
  width: min(100%, 460px);
  max-height: min(78dvh, 720px);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 1px solid color-mix(in srgb, var(--color-border) 66%, transparent);
  border-radius: 30px;
  background: color-mix(in srgb, var(--color-surface) 96%, transparent);
  box-shadow: 0 28px 90px rgba(15, 23, 42, 0.3);
  -webkit-backdrop-filter: blur(30px) saturate(170%);
  backdrop-filter: blur(30px) saturate(170%);
}

.mobile-project-handle {
  width: 38px;
  height: 5px;
  flex: 0 0 5px;
  align-self: center;
  margin-top: 8px;
  border-radius: 999px;
  background: var(--color-border);
}

.mobile-project-head {
  flex: none;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  padding: 16px 18px 14px;
  border-bottom: 1px solid var(--color-line);
}

.mobile-project-head > div {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.mobile-project-head > div > span {
  color: var(--color-primary);
  font: 700 0.58rem/1 var(--font-mono);
  letter-spacing: 0.14em;
}

.mobile-project-head h2 {
  margin: 0;
  color: var(--color-ink);
  font-family: var(--font-display);
  font-size: 1.65rem;
  font-weight: 720;
  letter-spacing: -0.035em;
}

.mobile-project-head p {
  overflow: hidden;
  margin: 2px 0 0;
  color: var(--color-ink-3);
  font-size: 0.7rem;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mobile-project-head > button {
  width: 44px;
  height: 44px;
  flex: 0 0 44px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 50%;
  background: var(--fill-secondary, var(--color-surface-soft));
  color: var(--color-ink-2);
  font-size: 1.25rem;
}

.mobile-project-list {
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  overflow-y: auto;
  padding: 14px;
  overscroll-behavior: contain;
}

.mobile-project-row {
  width: 100%;
  min-height: 68px;
  display: flex;
  align-items: center;
  padding: 8px 8px 8px 10px;
  border: 1px solid color-mix(in srgb, var(--color-border) 72%, transparent);
  border-radius: 18px;
  background: color-mix(in srgb, var(--color-surface-soft) 38%, var(--color-surface));
  color: var(--color-ink);
  text-align: left;
}

.mobile-project-main {
  min-width: 0;
  flex: 1;
  display: flex;
  align-items: center;
  gap: 11px;
  align-self: stretch;
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  text-align: left;
}

.mobile-project-row.active {
  border-color: color-mix(in srgb, var(--color-primary) 38%, var(--color-border));
  background: color-mix(in srgb, var(--color-primary-soft) 54%, var(--color-surface));
}

.mobile-project-avatar {
  width: 44px;
  height: 44px;
  display: grid;
  place-items: center;
  flex: 0 0 44px;
  border: 1px solid transparent;
  border-radius: 14px;
  font-size: 1.25rem;
}

.mobile-project-copy {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.mobile-project-copy strong {
  overflow: hidden;
  font-size: 0.95rem;
  font-weight: 640;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mobile-project-copy small {
  color: var(--color-ink-3);
  font-size: 0.65rem;
}

.mobile-project-current {
  color: var(--color-primary);
  font-size: 0.82rem;
  font-weight: 700;
}

.mobile-project-row-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex: 0 0 auto;
}

.mobile-project-row-actions button {
  width: 42px;
  height: 42px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 13px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
  color: var(--color-ink-2);
  font-size: 0.88rem;
}

.mobile-project-row-actions button.danger {
  background: color-mix(in srgb, var(--color-danger) 8%, transparent);
  color: var(--color-danger);
}

.mobile-project-loading,
.mobile-project-empty {
  min-height: 190px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  color: var(--color-ink-3);
  text-align: center;
  font-size: 0.75rem;
}

.mobile-project-empty > span {
  width: 48px;
  height: 48px;
  display: grid;
  place-items: center;
  border-radius: 15px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-size: 1.5rem;
}

.mobile-project-empty strong {
  color: var(--color-ink);
  font-size: 0.95rem;
}

.mobile-project-empty p {
  margin: 0;
}

.mobile-project-footer {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px calc(14px + env(safe-area-inset-bottom));
  border-top: 1px solid var(--color-line);
}

.mobile-project-add {
  width: 100%;
  min-height: 52px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 15px;
  border: 0;
  border-radius: 17px;
  background: var(--color-primary);
  color: #fff;
  font: 620 0.9rem var(--font-family);
}

.mobile-project-add > span {
  font-size: 1.25rem;
  font-weight: 400;
}

.mobile-project-add small {
  margin-left: auto;
  opacity: 0.76;
  font-size: 0.68rem;
  font-weight: 560;
}

.mobile-project-add:disabled {
  background: var(--color-surface-soft);
  color: var(--color-ink-3);
}

.mobile-project-footer > p {
  margin: 0;
  color: var(--color-ink-3);
  font-size: 0.64rem;
  line-height: 1.45;
  text-align: center;
}

.mobile-project-sheet-enter-active,
.mobile-project-sheet-leave-active {
  transition: opacity 180ms ease;
}

.mobile-project-sheet-enter-active .mobile-project-sheet,
.mobile-project-sheet-leave-active .mobile-project-sheet {
  transition: transform 280ms cubic-bezier(0.22, 1, 0.36, 1), opacity 180ms ease;
}

.mobile-project-sheet-enter-from,
.mobile-project-sheet-leave-to {
  opacity: 0;
}

.mobile-project-sheet-enter-from .mobile-project-sheet,
.mobile-project-sheet-leave-to .mobile-project-sheet {
  opacity: 0;
  transform: translateY(24px) scale(0.985);
}

@media (prefers-reduced-motion: reduce) {
  .mobile-project-sheet-enter-active,
  .mobile-project-sheet-leave-active,
  .mobile-project-sheet-enter-active .mobile-project-sheet,
  .mobile-project-sheet-leave-active .mobile-project-sheet {
    transition-duration: 0.01ms;
  }
}

@media (prefers-reduced-transparency: reduce), (prefers-contrast: more) {
  .mobile-project-backdrop {
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
  }

  .mobile-project-sheet {
    background: var(--color-surface);
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
  }
}
</style>
