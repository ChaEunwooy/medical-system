<script setup>
defineProps({
  visible: { type: Boolean, default: false },
  countdown: { type: Number, default: 15 }
})

defineEmits(['stay', 'logout'])
</script>

<template>
  <div v-if="visible" class="modal-mask">
    <div class="modal-card" style="width: 440px; text-align: center">
      <div class="idle-badge">公共终端隐私安全保护</div>
      <h3 style="margin: 10px 0 8px">长时间未操作，即将自动退卡</h3>
      <p class="biz-meta" style="margin-bottom: 14px">
        为保护您的个人身份与病历隐私，系统将在
        <strong style="color: var(--danger); font-size: 20px">{{ countdown }}</strong>
        秒后自动退出登录并清空当前导诊记录。
      </p>
      <div class="row" style="justify-content: center; gap: 12px">
        <button class="btn-navy" style="min-width: 150px" @click="$emit('stay')">继续办理业务</button>
        <button class="btn-outline" @click="$emit('logout')">立即退卡</button>
      </div>
    </div>
  </div>
</template>
