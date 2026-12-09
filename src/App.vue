<script setup lang="ts">
import { computed, defineAsyncComponent, ref, provide, onMounted } from 'vue'
import AppSidebar from './components/AppSidebar.vue'
import AppCalendar from './components/AppContent.vue'
import FeedbackHost from './components/common/FeedbackHost.vue'
import MobileTabBar from './components/MobileTabBar.vue'
import { getItem, setItem } from './storage'
import { activePage, closeMobileSidebar, mobileSidebarOpen } from './store'

const AppModal = defineAsyncComponent(() => import('./components/AppModal.vue'))
const WelcomeDialog = defineAsyncComponent(() => import('./components/WelcomeDialog.vue'))
const TodoPage = defineAsyncComponent(() => import('./components/TodoPage.vue'))
const DiaryPage = defineAsyncComponent(() => import('./components/DiaryPage.vue'))
const SettingsPage = defineAsyncComponent(() => import('./components/SettingsPage.vue'))

const showModal = ref(false)
const modalMode = ref<'add' | 'edit'>('add')
const editingProjectId = ref<number | null>(null)
const showWelcome = ref(false)
const currentPageComponent = computed(() => {
  if (activePage.value === 'settings') return SettingsPage
  if (activePage.value === 'todo') return TodoPage
  if (activePage.value === 'diary') return DiaryPage
  return AppCalendar
})

function openAddModal() {
  modalMode.value = 'add'
  editingProjectId.value = null
  showModal.value = true
}

function closeModal() {
  showModal.value = false
}

provide('showModal', showModal)
provide('modalMode', modalMode)
provide('editingProjectId', editingProjectId)
provide('openAddModal', openAddModal)
provide('closeModal', closeModal)
provide('openWelcomeGuide', () => {
  showWelcome.value = true
})

// Welcome dialog
onMounted(() => {
  if (!getItem('dake-welcomed')) {
    showWelcome.value = true
    setItem('dake-welcomed', '1')
  }
})

</script>

<template>
  <div class="app-layout">
    <div class="app-body">
      <AppSidebar />
      <Transition name="ios-page" mode="out-in">
        <component :is="currentPageComponent" />
      </Transition>
    </div>
    <AppModal v-if="showModal" />
    <button
      v-if="mobileSidebarOpen"
      type="button"
      class="mobile-sidebar-backdrop"
      aria-label="关闭导航"
      @click="closeMobileSidebar"
    />
    <MobileTabBar v-if="!mobileSidebarOpen" />
  </div>
  <WelcomeDialog v-if="showWelcome" v-model="showWelcome" />
  <FeedbackHost />
</template>

<style scoped>
.mobile-sidebar-backdrop {
  display: none;
}

@media (max-width: 900px) {
  .mobile-sidebar-backdrop {
    position: fixed;
    z-index: 480;
    inset: 0;
    display: block;
    border: 0;
    background: rgba(0, 0, 0, 0.26);
    -webkit-backdrop-filter: blur(5px);
    backdrop-filter: blur(5px);
  }
}
</style>
