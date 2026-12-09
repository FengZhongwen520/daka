<script setup lang="ts">
import { computed, inject, ref } from 'vue'
import {
  customWallpaper,
  glassOpacity,
  openWorkspace,
  requestLayoutArrangement,
  showLayoutGrid,
  snapToGrid,
  themeMode,
  weatherWallpaper,
  type ThemeMode,
} from '../store'
import { clearAllData } from '../db'
import { refreshWeather, weatherError } from '../utils/weather'
import { askConfirm, notify } from '../utils/feedback'
import SidebarIcon from './common/SidebarIcon.vue'
import EmailBindingDialog from './EmailBindingDialog.vue'
import PasswordResetDialog from './PasswordResetDialog.vue'
import ProjectSyncDialog from './ProjectSyncDialog.vue'
import {
  cloudUser,
  loginCloud,
  logoutCloud,
  registerCloud,
  storageBusy,
  storageError,
  storageMode,
  switchStorageMode,
} from '../storage'

type SettingsSection = 'account' | 'appearance' | 'mcp' | 'help' | 'data'

const openWelcomeGuide = inject<() => void>('openWelcomeGuide')!
const activeSection = ref<SettingsSection>('account')
const authMode = ref<'login' | 'register'>('login')
const cloudLoginId = ref('')
const cloudPassword = ref('')
const authError = ref('')
const showEmailBinding = ref(false)
const showPasswordReset = ref(false)
const showProjectSync = ref(false)
const wallpaperInput = ref<HTMLInputElement>()
const MCP_TOOLS = [
  'list_todo_lists · 查看清单',
  'list_todos · 筛选任务',
  'create_todo · 创建任务',
  'update_todo · 修改任务',
  'complete_todo · 完成或重开',
  'delete_todo · 删除任务',
]

const themeOptions: Array<{
  value: ThemeMode
  label: string
  detail: string
  icon: 'sun' | 'moon' | 'system'
}> = [
  { value: 'light', label: '浅色', detail: '明亮纸感', icon: 'sun' },
  { value: 'dark', label: '深色', detail: '低光环境', icon: 'moon' },
  { value: 'system', label: '跟随系统', detail: '自动切换', icon: 'system' },
]

const sections: Array<{
  id: SettingsSection
  label: string
  description: string
  icon: 'storage' | 'layout' | 'mcp' | 'help' | 'trash'
}> = [
  { id: 'account', label: '存储与用户', description: '账户、同步与登录', icon: 'storage' },
  { id: 'appearance', label: '外观与布局', description: '主题、壁纸与工作台', icon: 'layout' },
  { id: 'mcp', label: 'MCP', description: 'AI 接入与工具状态', icon: 'mcp' },
  { id: 'help', label: '使用帮助', description: '快速上手与隐私说明', icon: 'help' },
  { id: 'data', label: '数据管理', description: '清除当前存储数据', icon: 'trash' },
]

const currentSection = computed(() => sections.find(section => section.id === activeSection.value) ?? sections[0])
const themeLabel = computed(() => themeOptions.find(option => option.value === themeMode.value)?.label ?? '跟随系统')
const storageLabel = computed(() => storageMode.value === 'cloud' ? '云端存储' : '本地存储')
const mcpReady = computed(() => storageMode.value === 'cloud' && !!cloudUser.value)
const mcpEndpoint = computed(() => {
  const configured = String(import.meta.env.VITE_DAKA_SERVE_URL || '').trim()
  try {
    const url = new URL(configured || '/api', window.location.href)
    url.pathname = `${url.pathname.replace(/\/api\/?$/, '')}/mcp`.replace(/\/+/g, '/')
    url.search = ''
    url.hash = ''
    return url.toString()
  } catch {
    return `${window.location.origin}/mcp`
  }
})

function selectSection(section: SettingsSection) {
  activeSection.value = section
}

async function submitCloudAuth() {
  authError.value = ''
  const loginId = cloudLoginId.value.trim()
  if (!loginId || !cloudPassword.value) {
    authError.value = '请输入账号和密码'
    return
  }
  try {
    if (authMode.value === 'register') {
      await registerCloud(loginId, cloudPassword.value)
    } else {
      await loginCloud(loginId, cloudPassword.value)
    }
    cloudPassword.value = ''
    notify(authMode.value === 'register' ? '账号已创建并启用云端存储' : '已登录云端', 'success')
  } catch (reason) {
    authError.value = reason instanceof Error ? reason.message : '登录失败'
  }
}

async function applyStorageMode(mode: 'local' | 'cloud') {
  authError.value = ''
  try {
    await switchStorageMode(mode)
    notify(mode === 'cloud' ? '已切换到云端存储' : '已切换到本地存储', 'success')
    location.reload()
  } catch (reason) {
    authError.value = reason instanceof Error ? reason.message : '切换存储模式失败'
  }
}

async function onCloudLogout() {
  try {
    await logoutCloud()
    location.reload()
  } catch (reason) {
    authError.value = reason instanceof Error ? reason.message : '退出登录失败'
  }
}

async function toggleWeatherWallpaper() {
  if (weatherWallpaper.value) {
    weatherWallpaper.value = false
    return
  }
  const ready = await refreshWeather()
  if (!ready) {
    notify(weatherError.value || '天气服务暂时不可用', 'warning')
    return
  }
  weatherWallpaper.value = true
}

function triggerWallpaper() {
  if (weatherWallpaper.value) {
    notify('请先关闭天气壁纸', 'warning')
    return
  }
  wallpaperInput.value?.click()
}

function onWallpaperChange(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0]
  if (!file) return
  const reader = new FileReader()
  reader.onload = () => {
    customWallpaper.value = reader.result as string
    notify('自定义壁纸已更新', 'success')
  }
  reader.readAsDataURL(file)
  if (wallpaperInput.value) wallpaperInput.value.value = ''
}

function selectTheme(mode: ThemeMode) {
  themeMode.value = mode
}

async function copyMcpEndpoint() {
  try {
    await navigator.clipboard.writeText(mcpEndpoint.value)
    notify('MCP 地址已复制', 'success')
  } catch {
    notify(`无法自动复制，请手动复制：${mcpEndpoint.value}`, 'warning')
  }
}

function onProjectSyncCompleted() {
  location.reload()
}

async function onClearData() {
  try {
    const confirmed = await askConfirm(
      `将清除当前“${storageMode.value === 'cloud' ? '云端' : '本地'}”存储中的全部项目与组件数据。此操作不可恢复，建议先导出备份。`,
      '清除当前数据',
      { confirmText: '确认清除全部数据', danger: true },
    )
    if (!confirmed) return
    await clearAllData()
    notify('当前存储数据已清除', 'success')
    location.reload()
  } catch { /* Cancelled. */ }
}
</script>

<template>
  <main class="settings-page">
    <header class="settings-header">
      <div>
        <span class="settings-eyebrow">PREFERENCES</span>
        <h1>设置</h1>
        <p>账户、外观、MCP、帮助和数据管理现在集中在一个页面。</p>
      </div>
      <button type="button" class="settings-back" @click="openWorkspace">返回工作台</button>
    </header>

    <div class="settings-layout">
      <nav class="settings-nav" aria-label="设置分区">
        <button
          v-for="section in sections"
          :key="section.id"
          type="button"
          :class="{ active: activeSection === section.id }"
          :aria-current="activeSection === section.id ? 'page' : undefined"
          @click="selectSection(section.id)"
        >
          <span class="settings-nav-icon"><SidebarIcon :name="section.icon" /></span>
          <span>
            <strong>{{ section.label }}</strong>
            <small>{{ section.description }}</small>
          </span>
        </button>
      </nav>

      <section class="settings-content">
        <header class="settings-content-head">
          <div>
            <span>{{ currentSection.description }}</span>
            <h2>{{ currentSection.label }}</h2>
          </div>
          <span v-if="activeSection === 'account'" class="settings-status-chip">{{ storageLabel }}</span>
          <span v-else-if="activeSection === 'appearance'" class="settings-status-chip">{{ themeLabel }}</span>
          <span v-else-if="activeSection === 'mcp'" class="settings-status-chip" :class="{ good: mcpReady }">
            {{ mcpReady ? '可用' : '需云端登录' }}
          </span>
        </header>

        <div v-if="activeSection === 'account'" class="settings-panel">
          <section class="settings-card">
            <div class="settings-card-head">
              <div>
                <h3>存储位置</h3>
                <p>本地与云端互相隔离，切换前请先导出备份。</p>
              </div>
              <span class="settings-live-dot" :class="{ cloud: storageMode === 'cloud' }" />
            </div>
            <div class="settings-segmented" role="radiogroup" aria-label="存储位置">
              <button
                type="button"
                role="radio"
                :aria-checked="storageMode === 'local'"
                :class="{ active: storageMode === 'local' }"
                :disabled="storageBusy"
                @click="applyStorageMode('local')"
              >
                <strong>本地</strong>
                <span>仅当前浏览器</span>
              </button>
              <button
                type="button"
                role="radio"
                :aria-checked="storageMode === 'cloud'"
                :class="{ active: storageMode === 'cloud' }"
                :disabled="storageBusy || !cloudUser"
                @click="applyStorageMode('cloud')"
              >
                <strong>云端</strong>
                <span>加密同步</span>
              </button>
            </div>
          </section>

          <section v-if="cloudUser" class="settings-card">
            <div class="settings-card-head">
              <div>
                <h3>云端账号</h3>
                <p>用于跨设备同步、项目迁移和密码找回。</p>
              </div>
              <span class="settings-status-chip good">已登录</span>
            </div>
            <dl class="settings-definition-list">
              <div>
                <dt>账号</dt>
                <dd>{{ cloudUser.loginId }}</dd>
              </div>
              <div>
                <dt>邮箱</dt>
                <dd :class="{ muted: !cloudUser.email }">{{ cloudUser.email || '未绑定' }}</dd>
              </div>
            </dl>
            <div class="settings-action-row">
              <button type="button" @click="showEmailBinding = true">
                {{ cloudUser.email ? '更换绑定邮箱' : '绑定邮箱' }}
              </button>
              <button type="button" @click="showProjectSync = true">项目同步</button>
              <button type="button" class="quiet" :disabled="storageBusy" @click="onCloudLogout">退出登录</button>
            </div>
          </section>

          <section v-else class="settings-card">
            <div class="settings-card-head">
              <div>
                <h3>{{ authMode === 'register' ? '创建云端账号' : '登录云端账号' }}</h3>
                <p>云端数据在服务端加密保存，并支持项目同步。</p>
              </div>
            </div>
            <form class="settings-auth-form" @submit.prevent="submitCloudAuth">
              <label>
                <span>账号</span>
                <input v-model="cloudLoginId" type="text" autocomplete="username" maxlength="64" placeholder="输入账号" />
              </label>
              <label>
                <span>密码</span>
                <input
                  v-model="cloudPassword"
                  type="password"
                  :autocomplete="authMode === 'register' ? 'new-password' : 'current-password'"
                  minlength="8"
                  maxlength="128"
                  placeholder="至少 8 位"
                />
              </label>
              <button type="submit" class="settings-primary" :disabled="storageBusy">
                {{ storageBusy ? '处理中…' : authMode === 'register' ? '注册并启用云端' : '登录云端' }}
              </button>
            </form>
            <div class="settings-auth-links">
              <button
                type="button"
                @click="authMode = authMode === 'login' ? 'register' : 'login'; authError = ''"
              >{{ authMode === 'login' ? '没有账号？注册' : '已有账号？登录' }}</button>
              <button v-if="authMode === 'login'" type="button" @click="showPasswordReset = true">忘记密码</button>
            </div>
          </section>

          <p v-if="authError || storageError" class="settings-error">{{ authError || storageError }}</p>
        </div>

        <div v-else-if="activeSection === 'appearance'" class="settings-panel">
          <section class="settings-card">
            <div class="settings-card-head">
              <div>
                <h3>主题</h3>
                <p>控制整个工作台和设置页面的明暗外观。</p>
              </div>
            </div>
            <div class="settings-theme-grid" role="radiogroup" aria-label="主题">
              <button
                v-for="option in themeOptions"
                :key="option.value"
                type="button"
                role="radio"
                :aria-checked="themeMode === option.value"
                :class="{ active: themeMode === option.value }"
                @click="selectTheme(option.value)"
              >
                <span><SidebarIcon :name="option.icon" /></span>
                <strong>{{ option.label }}</strong>
                <small>{{ option.detail }}</small>
              </button>
            </div>
          </section>

          <section class="settings-card">
            <div class="settings-card-head">
              <div>
                <h3>壁纸</h3>
                <p>天气壁纸会随天气变化；自定义壁纸使用当前设备上的图片。</p>
              </div>
            </div>
            <div class="settings-row">
              <span><strong>天气壁纸</strong><small>随天气更新桌面背景和粒子效果</small></span>
              <button
                type="button"
                class="settings-switch"
                role="switch"
                :aria-checked="weatherWallpaper"
                @click="toggleWeatherWallpaper"
              ><i /></button>
            </div>
            <div class="settings-row">
              <span><strong>自定义壁纸</strong><small>{{ customWallpaper ? '已设置当前设备的图片' : '上传一张自己的图片' }}</small></span>
              <button type="button" class="settings-small-button" @click="triggerWallpaper">上传图片</button>
            </div>
            <input ref="wallpaperInput" type="file" accept="image/*" hidden @change="onWallpaperChange" />
            <button v-if="customWallpaper" type="button" class="settings-text-action danger" @click="customWallpaper = ''">
              清除自定义壁纸
            </button>
          </section>

          <section class="settings-card">
            <div class="settings-card-head">
              <div>
                <h3>布局</h3>
                <p>这些选项只影响工作台画布，不改变组件内容。</p>
              </div>
            </div>
            <div class="settings-row">
              <span><strong>网格吸附</strong><small>拖动组件时对齐 8px 网格</small></span>
              <button type="button" class="settings-switch" role="switch" :aria-checked="snapToGrid" @click="snapToGrid = !snapToGrid"><i /></button>
            </div>
            <div class="settings-row">
              <span><strong>显示布局网格</strong><small>辅助摆放与对齐组件</small></span>
              <button type="button" class="settings-switch" role="switch" :aria-checked="showLayoutGrid" @click="showLayoutGrid = !showLayoutGrid"><i /></button>
            </div>
            <label class="settings-range">
              <span><strong>玻璃不透明度</strong><small>调整工作台组件的透明材质</small></span>
              <span class="settings-range-value">{{ Math.round(glassOpacity * 100) }}%</span>
              <input v-model.number="glassOpacity" type="range" min="0.24" max="0.8" step="0.02" />
            </label>
            <button type="button" class="settings-wide-button" @click="requestLayoutArrangement">自动整理当前项目</button>
          </section>
        </div>

        <div v-else-if="activeSection === 'mcp'" class="settings-panel">
          <section class="settings-card settings-mcp-card">
            <div class="settings-card-head">
              <div>
                <h3>待办 MCP</h3>
                <p>让 AI 查询、创建、修改和删除当前账号的待办。</p>
              </div>
              <span class="settings-status-chip" :class="{ good: mcpReady }">
                {{ mcpReady ? '已连接云端' : '等待云端登录' }}
              </span>
            </div>
            <div class="settings-mcp-endpoint">
              <span>Streamable HTTP 地址</span>
              <code>{{ mcpEndpoint }}</code>
              <button type="button" class="settings-primary" @click="copyMcpEndpoint">复制地址</button>
            </div>
            <div class="settings-mcp-note">
              请求头需要 <code>Authorization: Bearer &lt;token&gt;</code>。MCP 只开放待办数据，不读取其他组件。
            </div>
          </section>

          <section class="settings-card">
            <div class="settings-card-head">
              <div>
                <h3>开放工具</h3>
                <p>当前仅暴露待办能力，AI 可以完成以下操作。</p>
              </div>
              <span class="settings-status-chip">{{ MCP_TOOLS.length }} 个</span>
            </div>
            <div class="settings-mcp-tools">
              <div v-for="tool in MCP_TOOLS" :key="tool">
                <span class="settings-mcp-tool-dot" />
                <code>{{ tool }}</code>
              </div>
            </div>
          </section>
        </div>

        <div v-else-if="activeSection === 'help'" class="settings-panel">
          <section class="settings-help-intro">
            <span>PAGE NEST GUIDE</span>
            <h3>先从四件事开始</h3>
            <p>页巢把搜索、收藏、专注、资讯和个人数据收进同一张桌面。</p>
          </section>
          <div class="settings-help-grid">
            <article><span>01</span><strong>搭建桌面</strong><p>点击右上角 ＋ 添加组件，拖动顶部移动、拖动边缘缩放。</p></article>
            <article><span>02</span><strong>集中规划待办</strong><p>侧边栏进入待办，使用智能视图、时间线和四象限集中处理任务。</p></article>
            <article><span>03</span><strong>建立信息流</strong><p>资讯雷达可配置专题、媒体源和隐私模式，离开页面后自动隐藏。</p></article>
            <article><span>04</span><strong>选择数据归属</strong><p>本地只留在浏览器；云端加密保存，并支持账号同步与邮箱找回。</p></article>
          </div>
          <section class="settings-card settings-help-action">
            <div class="settings-card-head">
              <div>
                <h3>完整使用指南</h3>
                <p>查看组件搭建、专注流程、隐私模式和存储说明。</p>
              </div>
              <button type="button" class="settings-primary" @click="openWelcomeGuide">打开指南</button>
            </div>
          </section>
        </div>

        <div v-else class="settings-panel">
          <section class="settings-danger-card">
            <span class="settings-danger-kicker">不可恢复操作</span>
            <h3>清除当前存储数据</h3>
            <p>将移除当前“{{ storageMode === 'cloud' ? '云端' : '本地' }}”存储中的全部项目、组件和关联数据。另一种存储不会受影响。</p>
            <div class="settings-danger-note">
              清除前建议先在“项目”菜单导出 JSON 备份。账号本身不会被删除。
            </div>
            <button type="button" @click="onClearData">清除当前存储数据</button>
          </section>
        </div>
      </section>
    </div>

    <EmailBindingDialog v-model="showEmailBinding" :current-email="cloudUser?.email" />
    <PasswordResetDialog v-model="showPasswordReset" />
    <ProjectSyncDialog v-model="showProjectSync" @completed="onProjectSyncCompleted" />
  </main>
</template>

<style scoped>
.settings-page {
  min-width: 0;
  flex: 1;
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--color-bg);
  color: var(--color-ink);
}
.settings-header {
  flex-shrink: 0;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
  padding: 24px 28px 16px;
}
.settings-eyebrow {
  color: var(--color-primary-hover);
  font: 760 0.57rem/1.2 var(--font-mono);
  letter-spacing: 0.11em;
}
.settings-header h1 {
  margin-top: 5px;
  font-size: clamp(1.65rem, 2.5vw, 2.05rem);
  font-weight: 790;
  letter-spacing: -0.045em;
  line-height: 1.08;
}
.settings-header p {
  margin-top: 7px;
  color: var(--color-ink-3);
  font-size: 0.69rem;
}
.settings-back {
  min-width: 92px;
  height: 34px;
  padding: 0 12px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 650 0.65rem var(--font-family);
}
.settings-back:hover { border-color: var(--color-primary); color: var(--color-primary-hover); }
.settings-layout {
  min-height: 0;
  flex: 1;
  display: grid;
  grid-template-columns: 238px minmax(0, 1fr);
  gap: 14px;
  padding: 0 18px 18px;
}
.settings-nav,
.settings-content {
  min-height: 0;
  border: 1px solid var(--color-border);
  border-radius: 14px;
  background: var(--color-surface);
}
.settings-nav {
  align-self: start;
  padding: 9px;
}
.settings-nav button {
  position: relative;
  width: 100%;
  min-height: 58px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border: 0;
  border-radius: 10px;
  background: transparent;
  color: var(--color-ink-2);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: background 160ms ease, color 160ms ease;
}
.settings-nav button:hover { background: color-mix(in srgb, var(--color-ink) 4%, transparent); }
.settings-nav button.active { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.settings-nav button.active::before {
  content: "";
  position: absolute;
  top: 12px;
  bottom: 12px;
  left: -9px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--color-primary);
}
.settings-nav-icon {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  flex: 0 0 30px;
  border-radius: 8px;
  background: color-mix(in srgb, var(--color-ink) 4%, transparent);
}
.settings-nav button.active .settings-nav-icon { background: color-mix(in srgb, var(--color-primary) 11%, transparent); }
.settings-nav-icon :deep(.sidebar-icon) { width: 17px; height: 17px; }
.settings-nav button > span:nth-child(2) { min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.settings-nav strong { font-size: 0.7rem; font-weight: 700; }
.settings-nav small { color: var(--color-ink-3); font-size: 0.56rem; }
.settings-content {
  overflow-y: auto;
  padding: 20px;
}
.settings-content-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--color-line);
}
.settings-content-head > div { display: flex; flex-direction: column; gap: 4px; }
.settings-content-head > div > span { color: var(--color-ink-3); font-size: 0.59rem; }
.settings-content-head h2 { font-size: 1.18rem; font-weight: 760; letter-spacing: -0.025em; }
.settings-status-chip {
  padding: 4px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
  color: var(--color-ink-3);
  font-size: 0.55rem;
  font-weight: 650;
}
.settings-status-chip.good { background: var(--color-primary-soft); color: var(--color-primary-hover); }
.settings-panel {
  width: min(820px, 100%);
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding-top: 16px;
  animation: settings-panel-in 180ms ease both;
}
.settings-card {
  padding: 16px;
  border: 1px solid var(--color-border);
  border-radius: 12px;
  background: color-mix(in srgb, var(--color-surface-soft) 38%, var(--color-surface));
}
.settings-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}
.settings-card-head > div { min-width: 0; display: flex; flex-direction: column; gap: 4px; }
.settings-card-head h3 { font-size: 0.78rem; font-weight: 730; }
.settings-card-head p { color: var(--color-ink-3); font-size: 0.62rem; line-height: 1.5; }
.settings-live-dot {
  width: 9px;
  height: 9px;
  flex: 0 0 9px;
  margin-top: 4px;
  border-radius: 50%;
  background: var(--color-ink-3);
}
.settings-live-dot.cloud { background: var(--color-primary); box-shadow: 0 0 0 4px var(--color-primary-soft); }
.settings-segmented {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  margin-top: 13px;
}
.settings-segmented button,
.settings-theme-grid button {
  border: 1px solid var(--color-border);
  border-radius: 10px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: border-color 160ms ease, background 160ms ease, transform 100ms ease;
}
.settings-segmented button { min-height: 58px; padding: 10px 12px; }
.settings-segmented button:hover,
.settings-theme-grid button:hover { border-color: color-mix(in srgb, var(--color-primary) 36%, var(--color-border)); }
.settings-segmented button:active,
.settings-theme-grid button:active { transform: scale(0.985); }
.settings-segmented button.active,
.settings-theme-grid button.active {
  border-color: color-mix(in srgb, var(--color-primary) 60%, var(--color-border));
  background: var(--color-primary-soft);
}
.settings-segmented button strong { display: block; font-size: 0.7rem; color: var(--color-ink); }
.settings-segmented button span { display: block; margin-top: 3px; color: var(--color-ink-3); font-size: 0.56rem; }
.settings-segmented button:disabled { opacity: 0.48; cursor: not-allowed; }
.settings-definition-list {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  margin-top: 13px;
}
.settings-definition-list > div {
  min-width: 0;
  padding: 9px 10px;
  border-radius: 8px;
  background: var(--color-surface);
}
.settings-definition-list dt { color: var(--color-ink-3); font-size: 0.55rem; }
.settings-definition-list dd {
  margin-top: 3px;
  overflow: hidden;
  color: var(--color-ink);
  font-size: 0.66rem;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.settings-definition-list dd.muted { color: var(--color-ink-3); font-weight: 500; }
.settings-action-row {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  margin-top: 10px;
}
.settings-action-row button,
.settings-small-button,
.settings-wide-button {
  min-height: 32px;
  padding: 0 10px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-ink-2);
  cursor: pointer;
  font: 640 0.61rem var(--font-family);
}
.settings-action-row button:hover,
.settings-small-button:hover,
.settings-wide-button:hover { border-color: var(--color-primary); color: var(--color-primary-hover); }
.settings-action-row button.quiet { margin-left: auto; border-color: transparent; background: transparent; color: var(--color-ink-3); }
.settings-auth-form {
  display: grid;
  grid-template-columns: 1fr 1fr auto;
  align-items: end;
  gap: 9px;
  margin-top: 14px;
}
.settings-auth-form label { min-width: 0; display: flex; flex-direction: column; gap: 5px; }
.settings-auth-form label span { color: var(--color-ink-2); font-size: 0.61rem; font-weight: 650; }
.settings-auth-form input {
  width: 100%;
  height: 36px;
  padding: 0 9px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  outline: none;
  background: var(--color-surface);
  color: var(--color-ink);
  font: 0.68rem var(--font-family);
}
.settings-auth-form input:focus { border-color: var(--color-primary); box-shadow: var(--focus-ring); }
.settings-primary {
  min-height: 36px;
  padding: 0 14px;
  border: 0;
  border-radius: 8px;
  background: var(--color-primary);
  color: #0d352d;
  cursor: pointer;
  font: 720 0.65rem var(--font-family);
}
.settings-primary:hover { background: var(--color-primary-hover); color: #fff; }
.settings-primary:disabled { opacity: 0.5; cursor: not-allowed; }
.settings-auth-links {
  display: flex;
  gap: 14px;
  margin-top: 10px;
}
.settings-auth-links button,
.settings-text-action {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--color-ink-3);
  cursor: pointer;
  font: 500 0.61rem var(--font-family);
  text-decoration: underline;
  text-decoration-color: color-mix(in srgb, currentColor 35%, transparent);
  text-underline-offset: 3px;
}
.settings-auth-links button:hover { color: var(--color-primary-hover); }
.settings-error { color: var(--color-danger); font-size: 0.64rem; line-height: 1.5; }
.settings-theme-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-top: 13px;
}
.settings-theme-grid button {
  min-height: 92px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 12px;
}
.settings-theme-grid button > span {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  margin-bottom: 3px;
  border-radius: 8px;
  background: color-mix(in srgb, var(--color-ink) 5%, transparent);
}
.settings-theme-grid :deep(.sidebar-icon) { width: 16px; height: 16px; }
.settings-theme-grid strong { color: var(--color-ink); font-size: 0.67rem; }
.settings-theme-grid small { color: var(--color-ink-3); font-size: 0.56rem; }
.settings-row {
  min-height: 50px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 9px 0;
  border-top: 1px solid color-mix(in srgb, var(--color-line) 74%, transparent);
}
.settings-row:first-of-type { margin-top: 11px; }
.settings-row > span,
.settings-range > span:first-child { min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.settings-row strong,
.settings-range strong { color: var(--color-ink-2); font-size: 0.67rem; font-weight: 650; }
.settings-row small,
.settings-range small { color: var(--color-ink-3); font-size: 0.56rem; }
.settings-switch {
  position: relative;
  width: 43px;
  height: 26px;
  flex: 0 0 43px;
  padding: 0;
  border: 0;
  border-radius: 999px;
  background: var(--color-border);
  cursor: pointer;
  transition: background 160ms ease;
}
.settings-switch i {
  position: absolute;
  top: 3px;
  left: 3px;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: #fff;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.18);
  transition: transform 160ms ease;
}
.settings-switch[aria-checked="true"] { background: var(--color-primary); }
.settings-switch[aria-checked="true"] i { transform: translateX(17px); }
.settings-range {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 6px 10px;
  padding: 12px 0;
  border-top: 1px solid color-mix(in srgb, var(--color-line) 74%, transparent);
}
.settings-range-value { color: var(--color-primary-hover); font-size: 0.61rem; font-weight: 700; }
.settings-range input { grid-column: 1 / -1; width: 100%; accent-color: var(--color-primary); }
.settings-wide-button { width: 100%; margin-top: 5px; }
.settings-text-action.danger { margin-top: 7px; color: var(--color-danger); }
.settings-help-intro {
  padding: 18px;
  border-radius: 12px;
  background: color-mix(in srgb, var(--color-primary) 7%, var(--color-surface));
}
.settings-help-intro > span { color: var(--color-primary-hover); font: 720 0.54rem var(--font-mono); letter-spacing: 0.08em; }
.settings-help-intro h3 { margin-top: 6px; font-size: 1.02rem; font-weight: 760; }
.settings-help-intro p { margin-top: 6px; color: var(--color-ink-2); font-size: 0.65rem; line-height: 1.55; }
.settings-help-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 9px;
}
.settings-help-grid article {
  padding: 13px;
  border: 1px solid var(--color-border);
  border-radius: 10px;
  background: var(--color-surface);
}
.settings-help-grid article > span { color: var(--color-primary-hover); font: 700 0.54rem var(--font-mono); }
.settings-help-grid strong { display: block; margin-top: 6px; color: var(--color-ink); font-size: 0.68rem; }
.settings-help-grid p { margin-top: 4px; color: var(--color-ink-3); font-size: 0.58rem; line-height: 1.55; }
.settings-help-action .settings-card-head { align-items: center; }
.settings-danger-card {
  padding: 18px;
  border: 1px solid color-mix(in srgb, var(--color-danger) 24%, var(--color-border));
  border-radius: 12px;
  background: color-mix(in srgb, var(--color-danger) 3%, var(--color-surface));
}
.settings-danger-kicker { color: var(--color-danger); font: 720 0.54rem var(--font-mono); letter-spacing: 0.07em; }
.settings-danger-card h3 { margin-top: 7px; font-size: 0.86rem; font-weight: 750; }
.settings-danger-card p { max-width: 620px; margin-top: 6px; color: var(--color-ink-2); font-size: 0.64rem; line-height: 1.6; }
.settings-danger-note {
  margin-top: 12px;
  padding: 9px 10px;
  border-radius: 8px;
  background: color-mix(in srgb, var(--color-danger) 5%, transparent);
  color: var(--color-ink-3);
  font-size: 0.59rem;
  line-height: 1.5;
}
.settings-danger-card > button {
  min-height: 36px;
  margin-top: 13px;
  padding: 0 13px;
  border: 1px solid color-mix(in srgb, var(--color-danger) 42%, var(--color-border));
  border-radius: 8px;
  background: var(--color-surface);
  color: var(--color-danger);
  cursor: pointer;
  font: 680 0.62rem var(--font-family);
}
.settings-danger-card > button:hover { background: var(--color-danger); color: #fff; }

/* iOS settings visual language */
.settings-page {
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
html.dark .settings-page {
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
.settings-header {
  padding: 26px 28px 17px;
}
.settings-eyebrow {
  font: 720 0.72rem/1.2 -apple-system, BlinkMacSystemFont, "SF Pro Text", sans-serif;
  letter-spacing: 0.045em;
}
.settings-header h1 {
  margin-top: 5px;
  font-size: 2.125rem;
  font-weight: 760;
  letter-spacing: -0.035em;
  line-height: 1.05;
}
.settings-header p {
  margin-top: 7px;
  color: var(--color-ink-2);
  font-size: 0.88rem;
  line-height: 1.45;
}
.settings-back {
  min-height: 36px;
  padding: 0 14px;
  border: 0;
  border-radius: 999px;
  background: var(--ios-fill);
  color: var(--color-ink);
  font-size: 0.84rem;
  font-weight: 590;
}
.settings-back:active { transform: scale(0.98); }
.settings-layout {
  grid-template-columns: 238px minmax(0, 1fr);
  gap: 14px;
  padding: 0 18px 18px;
}
.settings-nav {
  padding: 6px;
  border: 0;
  border-radius: 17px;
  background: var(--color-surface);
  box-shadow: var(--ios-shadow);
}
.settings-nav button {
  min-height: 54px;
  padding: 7px 9px;
  border-radius: 11px;
}
.settings-nav button:hover { background: var(--ios-fill); }
.settings-nav button.active {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}
.settings-nav button.active::before { display: none; }
.settings-nav-icon {
  width: 32px;
  height: 32px;
  flex-basis: 32px;
  border-radius: 9px;
  background: var(--ios-fill);
}
.settings-nav strong { font-size: 0.86rem; font-weight: 570; }
.settings-nav small { color: var(--color-ink-3); font-size: 0.68rem; }
.settings-content {
  overflow-y: auto;
  padding: 0 0 18px;
  border: 0;
  background: transparent;
  box-shadow: none;
}
.settings-content-head {
  padding: 4px 2px 15px;
  border-bottom: 0;
}
.settings-content-head > div > span {
  color: var(--color-ink-3);
  font-size: 0.72rem;
}
.settings-content-head h2 {
  font-size: 1.65rem;
  font-weight: 720;
  letter-spacing: -0.025em;
}
.settings-status-chip {
  padding: 4px 9px;
  background: var(--ios-fill);
  font-size: 0.7rem;
  font-weight: 560;
}
.settings-status-chip.good {
  background: var(--color-primary-soft);
}
.settings-panel {
  width: min(840px, 100%);
  gap: 14px;
  padding-top: 14px;
}
.settings-card {
  padding: 17px;
  border: 0;
  border-radius: 16px;
  background: var(--color-surface);
  box-shadow: var(--ios-shadow);
}
.settings-card-head h3 { font-size: 1.02rem; font-weight: 620; }
.settings-card-head p { color: var(--color-ink-2); font-size: 0.76rem; line-height: 1.5; }
.settings-segmented {
  padding: 3px;
  gap: 0;
  border-radius: 11px;
  background: var(--ios-fill);
}
.settings-segmented button {
  min-height: 58px;
  border: 0;
  border-radius: 8px;
  background: transparent;
}
.settings-segmented button.active {
  background: var(--color-surface);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.14);
}
.settings-segmented button strong { font-size: 0.9rem; font-weight: 570; }
.settings-segmented button span { font-size: 0.7rem; }
.settings-definition-list > div {
  padding: 10px 11px;
  background: var(--ios-fill);
}
.settings-definition-list dt { font-size: 0.69rem; }
.settings-definition-list dd { font-size: 0.86rem; font-weight: 560; }
.settings-action-row button,
.settings-small-button,
.settings-wide-button {
  min-height: 36px;
  border: 0;
  border-radius: 999px;
  background: var(--ios-fill);
  color: var(--color-ink);
  font-size: 0.78rem;
  font-weight: 560;
}
.settings-action-row button:hover,
.settings-small-button:hover,
.settings-wide-button:hover {
  background: var(--ios-fill-strong);
  color: var(--color-ink);
}
.settings-auth-form label span { font-size: 0.76rem; font-weight: 560; }
.settings-auth-form input {
  height: 40px;
  padding: 0 11px;
  border: 0;
  border-radius: 10px;
  background: var(--ios-fill);
  font-size: 0.9rem;
}
.settings-primary {
  min-height: 38px;
  border-radius: 999px;
  font-size: 0.82rem;
  font-weight: 620;
}
.settings-auth-links button,
.settings-text-action { font-size: 0.74rem; }
.settings-theme-grid {
  padding: 3px;
  gap: 5px;
  border-radius: 12px;
  background: var(--ios-fill);
}
.settings-theme-grid button {
  min-height: 98px;
  border: 0;
  border-radius: 10px;
  background: transparent;
}
.settings-theme-grid button:hover { background: color-mix(in srgb, var(--color-surface) 55%, transparent); }
.settings-theme-grid button.active {
  background: var(--color-surface);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.14);
}
.settings-theme-grid button > span { background: var(--ios-fill); }
.settings-theme-grid strong { font-size: 0.83rem; font-weight: 560; }
.settings-theme-grid small { font-size: 0.69rem; }
.settings-row {
  min-height: 58px;
  border-top-color: var(--color-line);
}
.settings-row strong,
.settings-range strong { font-size: 0.84rem; font-weight: 560; }
.settings-row small,
.settings-range small { font-size: 0.7rem; }
.settings-switch { width: 50px; height: 30px; flex-basis: 50px; background: var(--ios-fill-strong); }
.settings-switch i { width: 24px; height: 24px; }
.settings-switch[aria-checked="true"] { background: var(--color-primary); }
.settings-switch[aria-checked="true"] i { transform: translateX(20px); }
.settings-range-value { font-size: 0.75rem; }
.settings-help-intro {
  padding: 20px;
  border-radius: 16px;
  box-shadow: var(--ios-shadow);
}
.settings-help-intro > span { font-size: 0.68rem; }
.settings-help-intro h3 { font-size: 1.28rem; font-weight: 700; }
.settings-help-intro p { font-size: 0.8rem; }
.settings-help-grid { gap: 12px; }
.settings-help-grid article {
  padding: 15px;
  border: 0;
  border-radius: 15px;
  box-shadow: var(--ios-shadow);
}
.settings-help-grid article > span { font-size: 0.68rem; }
.settings-help-grid strong { font-size: 0.88rem; font-weight: 600; }
.settings-help-grid p { color: var(--color-ink-2); font-size: 0.74rem; }
.settings-danger-card {
  padding: 20px;
  border: 0;
  border-radius: 16px;
  box-shadow: var(--ios-shadow);
}
.settings-danger-card h3 { font-size: 1.02rem; font-weight: 620; }
.settings-danger-card p { color: var(--color-ink-2); font-size: 0.78rem; }
.settings-danger-note { background: var(--ios-fill); font-size: 0.72rem; }
.settings-danger-card > button {
  min-height: 40px;
  border: 0;
  border-radius: 999px;
  background: color-mix(in srgb, var(--color-danger) 8%, var(--color-surface));
  font-size: 0.78rem;
}
.settings-mcp-card { overflow: hidden; }
.settings-mcp-endpoint {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 6px 10px;
  margin-top: 14px;
  padding: 11px;
  border-radius: 12px;
  background: var(--ios-fill);
}
.settings-mcp-endpoint > span {
  grid-column: 1 / -1;
  color: var(--color-ink-3);
  font-size: 0.7rem;
}
.settings-mcp-endpoint code {
  min-width: 0;
  overflow-wrap: anywhere;
  color: var(--color-ink);
  font: 0.76rem/1.45 var(--font-mono);
}
.settings-mcp-endpoint .settings-primary { align-self: center; }
.settings-mcp-note {
  margin-top: 10px;
  padding: 10px 11px;
  border-radius: 11px;
  background: color-mix(in srgb, var(--status-idle) 8%, var(--color-surface));
  color: var(--color-ink-2);
  font-size: 0.72rem;
  line-height: 1.55;
}
.settings-mcp-note code { font-family: var(--font-mono); font-size: 0.7rem; }
.settings-mcp-tools {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 3px;
  margin-top: 12px;
  overflow: hidden;
  border-radius: 12px;
  background: var(--ios-fill);
}
.settings-mcp-tools > div {
  min-height: 42px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  background: color-mix(in srgb, var(--color-surface) 56%, transparent);
}
.settings-mcp-tool-dot {
  width: 7px;
  height: 7px;
  flex: 0 0 7px;
  border-radius: 50%;
  background: var(--color-primary);
}
.settings-mcp-tools code {
  color: var(--color-ink-2);
  font: 0.7rem/1.4 var(--font-mono);
}
@keyframes settings-panel-in {
  from { opacity: 0; transform: translateY(4px); }
  to { opacity: 1; transform: translateY(0); }
}
@media (max-width: 900px) {
  .settings-page {
    width: calc(100% - 22px);
    margin-left: 22px;
  }
  .settings-header {
    padding: calc(20px + env(safe-area-inset-top)) 16px 12px;
  }
  .settings-header h1 { font-size: 2.125rem; }
  .settings-header p { display: none; }
  .settings-back { width: 44px; min-height: 44px; padding: 0; overflow: hidden; border-radius: 22px; font-size: 0; }
  .settings-back::before { content: "‹"; font-size: 1.4rem; }
  .settings-layout {
    grid-template-columns: 1fr;
    gap: 8px;
    padding: 0 8px calc(8px + env(safe-area-inset-bottom));
  }
  .settings-nav {
    display: flex;
    gap: 5px;
    overflow-x: auto;
    padding: 6px;
    scrollbar-width: none;
  }
  .settings-nav::-webkit-scrollbar { display: none; }
  .settings-nav button {
    min-width: 128px;
    min-height: 52px;
    flex: 0 0 128px;
    padding: 7px 8px;
  }
  .settings-nav button.active::before { display: none; }
  .settings-nav small { display: none; }
  .settings-content { padding: 14px; }
  .settings-content-head h2 { font-size: 1.35rem; }
  .settings-auth-form { grid-template-columns: 1fr; }
  .settings-auth-form input { min-height: 44px; font-size: 17px; }
  .settings-primary { min-height: 44px; border-radius: 10px; }
  .settings-action-row button,
  .settings-small-button,
  .settings-wide-button { min-height: 44px; font-size: 0.78rem; }
  .settings-action-row button.quiet { margin-left: 0; }
  .settings-theme-grid { grid-template-columns: 1fr; }
  .settings-theme-grid button { min-height: 64px; flex-direction: row; align-items: center; }
  .settings-theme-grid button > span { margin: 0; }
  .settings-row { min-height: 60px; }
  .settings-switch { width: 50px; height: 30px; flex-basis: 50px; }
  .settings-switch i { width: 24px; height: 24px; }
  .settings-switch[aria-checked="true"] i { transform: translateX(20px); }
  .settings-help-grid,
  .settings-definition-list { grid-template-columns: 1fr; }
  .settings-mcp-endpoint,
  .settings-mcp-tools { grid-template-columns: 1fr; }
  .settings-mcp-endpoint .settings-primary {
    justify-self: start;
    min-height: 44px;
  }
  .settings-help-action .settings-card-head { align-items: flex-start; flex-direction: column; }
}
@media (prefers-reduced-motion: reduce) {
  .settings-panel { animation: none; }
  .settings-nav button,
  .settings-segmented button,
  .settings-theme-grid button,
  .settings-switch,
  .settings-switch i { transition-duration: 0.01ms; }
}
</style>
