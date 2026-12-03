<script setup>
defineProps({
  mainTab: { type: String, required: true }
})

defineEmits(['switch-tab'])
</script>

<template>
  <nav class="bottom-nav">
    <button class="nav-item" :class="{ active: mainTab === 'register' }" @click="$emit('switch-tab', 'register')">
      <svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor">
        <path d="M19 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2zm-2 10h-4v4h-2v-4H7v-2h4V7h2v4h4v2z"/>
      </svg>
      <span>看病挂号</span>
    </button>

    <button class="nav-item" :class="{ active: mainTab === 'query' }" @click="$emit('switch-tab', 'query')">
      <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
        <path d="M6 9V2h12v7M6 18H4a2 2 0 0 1-2-2v-5a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2v5a2 2 0 0 1-2 2h-2"/>
        <rect x="6" y="14" width="12" height="8"/>
      </svg>
      <span>打印与查询</span>
    </button>
  </nav>
</template>
