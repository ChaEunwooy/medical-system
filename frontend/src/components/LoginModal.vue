<script setup>
defineProps({
  visible: { type: Boolean, default: false },
  authMode: { type: String, default: 'login' },
  loginAccount: { type: String, default: '' },
  loginPassword: { type: String, default: '' },
  loginLoading: { type: Boolean, default: false }
})

defineEmits(['close', 'toggle-mode', 'update:loginAccount', 'update:loginPassword', 'submit'])
</script>

<template>
  <div v-if="visible" class="modal-mask" @click.self="$emit('close')">
    <div class="modal-card">
      <div class="row" style="justify-content: space-between; margin-bottom: 10px">
        <h3 style="margin: 0">{{ authMode === 'register' ? '注册新账号' : '身份识别登录' }}</h3>
        <button class="btn-outline" @click="$emit('toggle-mode')">
          {{ authMode === 'login' ? '没有账号？去注册' : '已有账号？去登录' }}
        </button>
      </div>
      <div v-if="authMode === 'login'" class="card-reader-box">
        <div class="card-reader-icon">
          <svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <rect x="2" y="5" width="20" height="14" rx="2"/>
            <circle cx="8" cy="12" r="2.2"/>
            <path d="M13 10h6M13 14h4"/>
          </svg>
        </div>
        <div>
          <strong>请将身份证或医保卡放在机器感应区</strong>
          <span>不方便刷卡时，也可在下方直接输入证件号或手机号</span>
        </div>
      </div>
      <p v-else class="biz-meta">
        请输入手机号与6位以上密码完成自助建号
      </p>
      <input
        :value="loginAccount"
        :placeholder="authMode === 'register' ? '请输入11位手机号' : '请输入18位身份证号或11位手机号'"
        style="width: 100%; margin-bottom: 10px"
        @input="$emit('update:loginAccount', $event.target.value)"
        @keyup.enter="$emit('submit')"
      />
      <input
        v-if="authMode === 'register' || /^1\d{0,10}$/.test((loginAccount || '').trim())"
        :value="loginPassword"
        type="password"
        :placeholder="authMode === 'register' ? '请设置登录密码（至少6位）' : '请输入登录密码'"
        style="width: 100%; margin-bottom: 14px"
        @input="$emit('update:loginPassword', $event.target.value)"
        @keyup.enter="$emit('submit')"
      />
      <div class="row" style="margin-bottom: 14px">
        <button class="btn-navy" style="flex: 1" :disabled="loginLoading" @click="$emit('submit')">
          {{ loginLoading ? '处理中...' : (authMode === 'register' ? '立即注册并登录' : '确认识别') }}
        </button>
        <button class="btn-outline" @click="$emit('close')">取消</button>
      </div>
      <div v-if="authMode === 'login'" class="demo-bar">
        <span>测试演示快捷通道：</span>
        <button class="demo-link-btn" @click="$emit('submit', '430102199501011234')">张三身份证</button>
        <button class="demo-link-btn" @click="$emit('submit', '13800138000', '123456')">演示手机号</button>
      </div>
    </div>
  </div>
</template>
