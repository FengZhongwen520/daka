<script setup lang="ts">
defineProps<{
  name: 'projects' | 'todo' | 'diary' | 'mcp' | 'settings' | 'storage' | 'wallpaper' | 'layout' | 'help' | 'trash' | 'sun' | 'moon' | 'system' | 'chevron-left' | 'chevron-right'
}>()
</script>

<template>
  <svg
    class="sidebar-icon"
    viewBox="0 0 24 24"
    fill="none"
    aria-hidden="true"
  >
    <template v-if="name === 'projects'">
      <path d="M4.5 8.25h15v9.25a2 2 0 0 1-2 2h-11a2 2 0 0 1-2-2V8.25Z" />
      <path d="M6.5 8.25V6.5a2 2 0 0 1 2-2h7a2 2 0 0 1 2 2v1.75" />
      <path d="M8 12.25h8M8 15.75h5" />
    </template>

    <template v-else-if="name === 'todo'">
      <path d="M5 5.25h14a1.75 1.75 0 0 1 1.75 1.75v11A1.75 1.75 0 0 1 19 19.75H5A1.75 1.75 0 0 1 3.25 18V7A1.75 1.75 0 0 1 5 5.25Z" />
      <path d="m7 10 1.25 1.25L10.5 9M12.5 10h4M7 15l1.25 1.25L10.5 14M12.5 15h4" />
    </template>

    <template v-else-if="name === 'diary'">
      <path d="M6 3.75h11.75A2.25 2.25 0 0 1 20 6v12.25H6A2.25 2.25 0 0 1 3.75 16V6A2.25 2.25 0 0 1 6 3.75Z" />
      <path d="M6 3.75v14.5M9.25 8h7M9.25 11.5h5.5" />
    </template>

    <template v-else-if="name === 'mcp'">
      <circle cx="12" cy="5" r="2.25" />
      <circle cx="5" cy="17" r="2.25" />
      <circle cx="19" cy="17" r="2.25" />
      <path d="m10.55 7 2.9 5.55M6.45 15.35 10.4 8.6M17.55 15.35 13.6 8.6M7.25 17h9.5" />
    </template>

    <template v-else-if="name === 'settings'">
      <circle cx="12" cy="12" r="3" />
      <path d="M19.2 13.5a7.8 7.8 0 0 0 0-3l1.5-1.2-1.8-3.1-1.8.7a7.8 7.8 0 0 0-2.6-1.5L14.2 3h-3.6l-.3 2.4a7.8 7.8 0 0 0-2.6 1.5l-1.8-.7-1.8 3.1 1.5 1.2a7.8 7.8 0 0 0 0 3l-1.5 1.2 1.8 3.1 1.8-.7a7.8 7.8 0 0 0 2.6 1.5l.3 2.4h3.6l.3-2.4a7.8 7.8 0 0 0 2.6-1.5l1.8.7 1.8-3.1-1.5-1.2Z" />
    </template>

    <template v-else-if="name === 'wallpaper'">
      <rect x="3.5" y="4.5" width="17" height="15" rx="2.5" />
      <circle cx="8.5" cy="9" r="1.5" />
      <path d="m6 16 3.75-3.75 2.75 2.75 2.25-2.25L20 17" />
    </template>

    <template v-else-if="name === 'storage'">
      <ellipse cx="12" cy="6" rx="7.5" ry="3" />
      <path d="M4.5 6v6c0 1.66 3.36 3 7.5 3s7.5-1.34 7.5-3V6" />
      <path d="M4.5 12v6c0 1.66 3.36 3 7.5 3s7.5-1.34 7.5-3v-6" />
    </template>

    <template v-else-if="name === 'layout'">
      <rect x="3.5" y="4" width="17" height="16" rx="2.5" />
      <path d="M9.5 4v16M3.5 10h6M9.5 14.5h11" />
    </template>

    <template v-else-if="name === 'help'">
      <circle cx="12" cy="12" r="8.5" />
      <path d="M9.75 9.25a2.35 2.35 0 1 1 3.2 2.18c-.8.35-.95.88-.95 1.57" />
      <path d="M12 16.75h.01" />
    </template>

    <template v-else-if="name === 'trash'">
      <path d="M5.5 7.5h13M9 7.5V5.25h6V7.5M7.5 7.5l.75 11h7.5l.75-11" />
      <path d="M10.25 10.5v5M13.75 10.5v5" />
    </template>

    <template v-else-if="name === 'sun'">
      <circle cx="12" cy="12" r="3.5" />
      <path d="M12 3.5v2M12 18.5v2M3.5 12h2M18.5 12h2M6 6l1.4 1.4M16.6 16.6 18 18M18 6l-1.4 1.4M7.4 16.6 6 18" />
    </template>

    <template v-else-if="name === 'moon'">
      <path d="M19 14.2A7.75 7.75 0 0 1 9.8 5a7.5 7.5 0 1 0 9.2 9.2Z" />
    </template>

    <template v-else-if="name === 'system'">
      <rect x="3.5" y="4.5" width="17" height="12" rx="2" />
      <path d="M8 20.5h8M12 16.5v4" />
    </template>

    <path
      v-else-if="name === 'chevron-left'"
      d="m14.5 6.5-5.5 5.5 5.5 5.5"
    />
    <path
      v-else
      d="m9.5 6.5 5.5 5.5-5.5 5.5"
    />
  </svg>
</template>

<style scoped>
.sidebar-icon {
  width: 18px;
  height: 18px;
  display: block;
  stroke: currentColor;
  stroke-width: 1.65;
  stroke-linecap: round;
  stroke-linejoin: round;
}
</style>
