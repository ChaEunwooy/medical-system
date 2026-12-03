<script setup>
import { nextTick, ref, watch } from 'vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  messages: { type: Array, required: true },
  clarifyOptions: { type: Array, required: true },
  selectedClarify: { type: Array, required: true },
  triageRec: { type: Object, default: null },
  emergencyAlert: { type: String, default: '' },
  proxyBooking: { type: Boolean, default: false },
  chatInput: { type: String, default: '' },
  chatLoading: { type: Boolean, default: false }
})

const emit = defineEmits([
  'toggle-open',
  'close',
  'toggle-clarify',
  'submit-clarify',
  'send-chat',
  'reset-session',
  'proxy-book',
  'go-recommended-dept',
  'update:chatInput'
])

const chatBodyRef = ref(null)

function scrollToBottom() {
  nextTick(() => {
    if (chatBodyRef.value) {
      chatBodyRef.value.scrollTop = chatBodyRef.value.scrollHeight
    }
  })
}

watch(
  () => [
    props.messages.length,
    props.messages[props.messages.length - 1]?.content,
    props.clarifyOptions.length,
    props.triageRec,
    props.open
  ],
  scrollToBottom,
  { immediate: true }
)
</script>

<template>
  <!-- 收起状态：右上角悬浮胶囊按钮 -->
  <div v-if="!open" class="floating-triage-wrap">
    <button class="floating-triage-pill" @click="$emit('toggle-open')">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2">
        <path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/>
      </svg>
      <span>智能导诊小助手</span>
      <span v-if="triageRec" class="floating-dot"></span>
    </button>
  </div>

  <!-- 展开状态（常态打开）：右侧常驻栏，绝不遮挡左侧业务卡片 -->
  <aside v-else class="triage-sidebar">
    <div class="floating-triage-panel">
      <div class="floating-panel-head">
        <div>
          <strong>智能导诊小助手</strong>
        </div>
        <div class="row" style="gap: 6px">
          <button class="floating-icon-btn" title="重新开始" @click="$emit('reset-session')">重来</button>
          <button class="floating-icon-btn" title="收起" @click="$emit('close')">✕</button>
        </div>
      </div>

      <div v-if="emergencyAlert" class="emergency-alert-box">
        <strong>⚠ 高危急症预警 · 请优先急诊就医</strong>
        <span>{{ emergencyAlert }}</span>
      </div>

      <div ref="chatBodyRef" class="floating-chat-body">
        <div v-for="(m, idx) in messages" :key="idx" class="msg" :class="m.role">
          {{ m.content || '...' }}
        </div>
      </div>

      <div v-if="clarifyOptions.length" class="floating-clarify">
        <div style="font-size: 13px; font-weight: 700; margin-bottom: 8px; color: var(--navy)">
          请点选是否还有以下不舒服（没有就点白色按钮）：
        </div>
        <div class="row" style="margin-bottom: 8px; gap: 6px">
          <button
            v-for="opt in clarifyOptions"
            :key="opt"
            class="clarify-opt"
            :class="{ selected: selectedClarify.includes(opt) }"
            @click="$emit('toggle-clarify', opt)"
          >
            {{ selectedClarify.includes(opt) ? '✓ ' : '' }}{{ opt }}
          </button>
        </div>
        <div class="row" style="gap: 8px">
          <button class="btn-navy" style="padding: 7px 14px; font-size: 13px" @click="$emit('submit-clarify')">选好了，发送</button>
          <button class="btn-outline" style="padding: 7px 12px; font-size: 13px" @click="$emit('send-chat', '以上都没有，请直接为我推荐科室')">
            以上都没有
          </button>
        </div>
      </div>

      <div v-if="triageRec" class="floating-rec-bar">
        <button class="btn-navy" style="flex: 1; padding: 9px 14px; font-size: 13px" :disabled="proxyBooking" @click="$emit('proxy-book')">
          {{ proxyBooking ? '正在为您挂号...' : `需要代理挂号（${triageRec.deptName} → 去支付）` }}
        </button>
        <button class="btn-outline" style="padding: 9px 12px; font-size: 13px" @click="$emit('go-recommended-dept')">
          自己选医生
        </button>
      </div>

      <div class="floating-input-row">
        <input
          :value="chatInput"
          placeholder="说说哪里不舒服，如：头晕、发烧..."
          style="flex: 1"
          @input="$emit('update:chatInput', $event.target.value)"
          @keyup.enter="$emit('send-chat')"
        />
        <button class="btn-navy" style="padding: 10px 18px" :disabled="chatLoading" @click="$emit('send-chat')">
          {{ chatLoading ? '...' : '发送' }}
        </button>
      </div>
    </div>
  </aside>
</template>
