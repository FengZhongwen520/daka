<script setup lang="ts">
import { activePage, openDiaryPage, openSettingsPage, openTodoPage, openWorkspace } from '../store'

const tabs = [
  { key: 'workspace', label: '工作台', action: openWorkspace },
  { key: 'todo', label: '待办', action: openTodoPage },
  { key: 'diary', label: '日记', action: openDiaryPage },
  { key: 'settings', label: '设置', action: openSettingsPage },
] as const
</script>

<template>
  <nav class="mobile-tabbar" aria-label="主导航">
    <button
      v-for="tab in tabs"
      :key="tab.key"
      type="button"
      class="mobile-tab"
      :class="{ active: activePage === tab.key }"
      :aria-current="activePage === tab.key ? 'page' : undefined"
      @click="tab.action()"
    >
      <span class="mobile-tab-icon" aria-hidden="true">
        <svg v-if="tab.key === 'workspace'" viewBox="0 0 24 24">
          <path d="M4 10.5 12 4l8 6.5V20H4Z" />
          <path d="M9 20v-6h6v6" />
        </svg>
        <svg v-else-if="tab.key === 'todo'" viewBox="0 0 24 24">
          <rect x="4" y="4.5" width="16" height="15" rx="3" />
          <path d="m7.5 9 1.5 1.5L12 7.5M13.5 9H17M7.5 15 9 16.5l3-3M13.5 15H17" />
        </svg>
        <svg v-else-if="tab.key === 'diary'" viewBox="0 0 24 24">
          <path d="M6 4h12.5A1.5 1.5 0 0 1 20 5.5V20H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Z" />
          <path d="M7 4v16M10 9h6M10 13h4" />
        </svg>
        <svg v-else viewBox="0 0 24 24">
          <circle cx="12" cy="12" r="3" />
          <path d="M19.2 13.5a7.8 7.8 0 0 0 0-3l1.5-1.2-1.8-3.1-1.8.7a7.8 7.8 0 0 0-2.6-1.5L14.2 3h-4.4l-.3 2.4a7.8 7.8 0 0 0-2.6 1.5l-1.8-.7-1.8 3.1 1.5 1.2a7.8 7.8 0 0 0 0 3l-1.5 1.2 1.8 3.1 1.8-.7a7.8 7.8 0 0 0 2.6 1.5l.3 2.4h4.4l.3-2.4a7.8 7.8 0 0 0 2.6-1.5l1.8.7 1.8-3.1Z" />
        </svg>
      </span>
      <span>{{ tab.label }}</span>
    </button>
  </nav>
</template>

<style scoped>
.mobile-tabbar {
  display: none;
}

@media (max-width: 900px) {
  .mobile-tabbar {
    position: fixed;
    z-index: 700;
    bottom: calc(10px + env(safe-area-inset-bottom));
    left: 50%;
    width: min(calc(100% - 24px), 440px);
    min-height: 62px;
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 2px;
    padding: 6px;
    border: 1px solid color-mix(in srgb, var(--color-border) 68%, transparent);
    border-radius: 999px;
    background: color-mix(in srgb, var(--color-surface) 80%, transparent);
    box-shadow:
      0 2px 5px rgba(15, 23, 42, 0.05),
      0 14px 38px rgba(15, 23, 42, 0.16);
    transform: translateX(-50%);
    -webkit-backdrop-filter: blur(28px) saturate(180%);
    backdrop-filter: blur(28px) saturate(180%);
  }

  .mobile-tab {
    min-width: 0;
    min-height: 46px;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
    gap: 3px;
    padding: 3px 4px;
    border: 0;
    border-radius: 999px;
    background: transparent;
    color: var(--color-ink-3);
    font: 520 0.68rem/1 var(--font-family);
  }

  .mobile-tab:active {
    background: var(--fill-secondary, var(--color-primary-soft));
  }

  .mobile-tab.active {
    background: color-mix(in srgb, var(--color-primary-soft) 72%, transparent);
    color: var(--color-primary);
  }

  .mobile-tab-icon {
    width: 26px;
    height: 25px;
    display: grid;
    place-items: center;
    border-radius: 8px;
  }

  .mobile-tab.active .mobile-tab-icon {
    background: var(--color-primary-soft);
  }

  .mobile-tab-icon svg {
    width: 21px;
    height: 21px;
    fill: none;
    stroke: currentColor;
    stroke-width: 1.7;
    stroke-linecap: round;
    stroke-linejoin: round;
  }
}

@media (prefers-reduced-transparency: reduce), (prefers-contrast: more) {
  .mobile-tabbar {
    background: var(--color-surface);
    -webkit-backdrop-filter: none;
    backdrop-filter: none;
  }
}
</style>
