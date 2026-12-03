<script setup>
defineProps({
  messages: { type: Array, required: true },
  clarifyOptions: { type: Array, required: true },
  selectedClarify: { type: Array, required: true },
  triageRec: { type: Object, default: null },
  proxyBooking: { type: Boolean, default: false },
  chatInput: { type: String, default: '' },
  chatLoading: { type: Boolean, default: false }
})

defineEmits([
  'back',
  'toggle-clarify',
  'submit-clarify',
  'send-chat',
  'reset-session',
  'proxy-book',
  'go-recommended-dept',
  'update:chatInput'
])
</script>

<template>
  <section>
    <div class="section-bar">
      <div class="section-bar-left">
        <button class="btn-back" @click="$emit('back')">← 返回</button>
        <h2>智能导诊小助手</h2>
        <span>用大白话说说哪里不舒服，导医帮您匹配科室并辅助挂号</span>
      </div>
    </div>

    <div class="panel-box">
      <div class="chat-box">
        <div v-for="(m, idx) in messages" :key="idx" class="msg" :class="m.role">
          {{ m.content || '...' }}
        </div>
      </div>

      <div v-if="clarifyOptions.length" class="clarify-box">
        <div style="font-weight: 700; margin-bottom: 10px; color: var(--navy)">
          请点选是否还有下面这些不舒服（可多选，没有就点白色按钮）：
        </div>
        <div class="row" style="margin-bottom: 10px">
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
        <div class="row">
          <button class="btn-navy" @click="$emit('submit-clarify')">选好了，发送</button>
          <button class="btn-outline" @click="$emit('send-chat', '以上都没有，请直接为我推荐科室')">
            以上都没有，帮我选科室
          </button>
        </div>
      </div>

      <div class="row" style="margin-bottom: 12px">
        <button v-if="triageRec" class="btn-navy" :disabled="proxyBooking" @click="$emit('proxy-book')">
          {{ proxyBooking ? '正在为您挂号...' : `需要代理挂号（${triageRec.deptName} → 去支付）` }}
        </button>
        <button v-if="triageRec" class="btn-outline" @click="$emit('go-recommended-dept')">
          自己选【{{ triageRec.deptName }}】医生
        </button>
        <button class="btn-outline" @click="$emit('reset-session')">重新开始</button>
      </div>

      <div class="row">
        <input
          :value="chatInput"
          placeholder="请输入哪里不舒服（比如：头晕、小孩发烧、腿疼）..."
          style="flex: 1"
          @input="$emit('update:chatInput', $event.target.value)"
          @keyup.enter="$emit('send-chat')"
        />
        <button class="btn-navy" :disabled="chatLoading" @click="$emit('send-chat')">
          {{ chatLoading ? '正在看...' : '发送' }}
        </button>
      </div>
    </div>
  </section>
</template>
