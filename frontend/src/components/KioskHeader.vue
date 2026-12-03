<script setup>
defineProps({
  nowText: { type: String, required: true },
  user: { type: Object, default: null },
  elderMode: { type: Boolean, default: false },
  voiceEnabled: { type: Boolean, default: true }
})

defineEmits(['go-home', 'login', 'logout', 'toggle-elder', 'toggle-voice'])
</script>

<template>
  <header class="kiosk-header">
    <div class="kiosk-brand" style="cursor: pointer" @click="$emit('go-home')">
      <div class="kiosk-logo">
        <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor">
          <path d="M10 4h4v6h6v4h-6v6h-4v-6H4v-4h6V4z"/>
        </svg>
      </div>
      <div>
        <h1>第一人民医院 · 门诊自助服务系统</h1>
      </div>
    </div>

    <div class="kiosk-meta">
      <div class="kiosk-clock">{{ nowText }}</div>
      <div class="kiosk-loc">
        <span>门诊 1层大厅 | 机器号：ST-01-03</span>
        <button class="header-pill-btn" :class="{ active: voiceEnabled }" @click="$emit('toggle-voice')">
          {{ voiceEnabled ? '语音播报：开' : '语音播报：关' }}
        </button>
        <button class="header-pill-btn" :class="{ active: elderMode }" @click="$emit('toggle-elder')">
          {{ elderMode ? '大字关怀版 ✓' : '大字关怀版' }}
        </button>
        <button v-if="user" class="user-chip" @click="$emit('logout')">已刷卡 #{{ user.userId }} · 退卡</button>
        <button v-else class="user-chip" @click="$emit('login')">刷身份证登录</button>
      </div>
    </div>
  </header>
</template>
