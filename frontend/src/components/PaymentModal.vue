<script setup>
import { computed, onUnmounted, ref, watch } from 'vue'

const props = defineProps({
  order: { type: Object, default: null },
  deptMap: { type: Object, required: true },
  doctorMap: { type: Object, required: true },
  patientMap: { type: Object, required: true },
  paying: { type: Boolean, default: false }
})

defineEmits(['close', 'confirm-pay'])

const payMethod = ref('medicare') // medicare | wechat | alipay
const remainSeconds = ref(900)
let timer = null

watch(
  () => props.order,
  (val) => {
    clearInterval(timer)
    if (val) {
      payMethod.value = 'medicare'
      if (val.expireTime) {
        const expireMs = new Date(val.expireTime).getTime()
        remainSeconds.value = Number.isNaN(expireMs)
          ? 900
          : Math.max(0, Math.floor((expireMs - Date.now()) / 1000))
      } else {
        remainSeconds.value = 900
      }
      timer = setInterval(() => {
        if (remainSeconds.value > 0) remainSeconds.value -= 1
      }, 1000)
    }
  },
  { immediate: true }
)

onUnmounted(() => clearInterval(timer))

const countdownText = computed(() => {
  const m = String(Math.floor(remainSeconds.value / 60)).padStart(2, '0')
  const s = String(remainSeconds.value % 60).padStart(2, '0')
  return `${m}:${s}`
})

const totalFee = computed(() => Number(props.order?.fee || 0))
const medicareCover = computed(() => (payMethod.value === 'medicare' ? Math.round(totalFee.value * 0.6 * 100) / 100 : 0))
const selfPay = computed(() => Math.max(0, Math.round((totalFee.value - medicareCover.value) * 100) / 100))
const isRxBill = computed(() => Boolean(props.order?.billNo))
const displayOrderNo = computed(() => props.order?.billNo || props.order?.orderNo || '-')
const displayPatient = computed(() => props.order?.patientName || props.patientMap[props.order?.patientId]?.name || '本人')
const displayTitle = computed(() => {
  if (props.order?.title) return `${props.order.title}（${props.order.doctorName}）`
  return `${props.deptMap[props.order?.deptId]?.name || ''} · ${props.doctorMap[props.order?.doctorId]?.name || ''}`
})
</script>

<template>
  <div v-if="order" class="modal-mask" @click.self="$emit('close')">
    <div class="modal-card" style="width: 520px">
      <div class="row" style="justify-content: space-between; margin-bottom: 12px">
        <h3 style="margin: 0">{{ isRxBill ? '处方 / 检查聚合收银台' : '门诊挂号聚合收银台' }}</h3>
        <span class="tag wait">支付倒计时 {{ countdownText }}</span>
      </div>

      <div class="pay-summary-box">
        <div class="pay-summary-row">
          <span>就诊人</span>
          <strong>{{ displayPatient }}</strong>
        </div>
        <div class="pay-summary-row">
          <span>{{ isRxBill ? '收费项目' : '就诊科室 / 医师' }}</span>
          <strong>{{ displayTitle }}</strong>
        </div>
        <div class="pay-summary-row">
          <span>{{ isRxBill ? '处方/检查单号' : '挂号单号' }}</span>
          <span>{{ displayOrderNo }}</span>
        </div>
        <div v-if="isRxBill && order.items?.length" class="pay-rx-items">
          <div v-for="(it, idx) in order.items" :key="idx" class="pay-rx-item">
            <span>{{ it.name }} {{ it.qty }}</span>
            <span>￥{{ Number(it.amount).toFixed(2) }}</span>
          </div>
        </div>
        <div class="pay-summary-row">
          <span>账单总额</span>
          <span>￥{{ totalFee.toFixed(2) }}</span>
        </div>
        <div v-if="payMethod === 'medicare'" class="pay-summary-row" style="color: #15803d">
          <span>医保统筹基金支付（60%）</span>
          <strong>-￥{{ medicareCover.toFixed(2) }}</strong>
        </div>
        <div class="pay-summary-total">
          <span>本次应付（个人自付）</span>
          <strong>￥{{ selfPay.toFixed(2) }}</strong>
        </div>
      </div>

      <div class="pay-method-tabs">
        <button
          type="button"
          class="pay-tab"
          :class="{ active: payMethod === 'medicare' }"
          @click="payMethod = 'medicare'"
        >
          <span class="pay-tab-dot medicare"></span>
          医保统筹刷卡
        </button>
        <button
          type="button"
          class="pay-tab"
          :class="{ active: payMethod === 'wechat' }"
          @click="payMethod = 'wechat'"
        >
          <span class="pay-tab-dot wechat"></span>
          微信扫码
        </button>
        <button
          type="button"
          class="pay-tab"
          :class="{ active: payMethod === 'alipay' }"
          @click="payMethod = 'alipay'"
        >
          <span class="pay-tab-dot alipay"></span>
          支付宝扫码
        </button>
      </div>

      <div class="pay-qr-panel">
        <div v-if="payMethod === 'medicare'" class="pay-medicare-guide">
          <div class="pay-qr-icon">
            <svg width="36" height="36" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <rect x="2" y="5" width="20" height="14" rx="2"/>
              <circle cx="8" cy="12" r="2"/>
              <path d="M13 10h6M13 14h4"/>
            </svg>
          </div>
          <div>
            <strong>请刷实体社保卡或展示电子医保码</strong>
            <span>系统已自动计算医保统筹报销，自付部分支持个人账户扣款</span>
          </div>
        </div>
        <div v-else class="pay-qr-box">
          <!-- 模拟医院聚合支付二维码 -->
          <svg width="92" height="92" viewBox="0 0 24 24" fill="#0f172a">
            <path d="M3 3h7v7H3V3zm2 2v3h3V5H5zm9-2h7v7h-7V3zm2 2v3h3V5h-3zM3 14h7v7H3v-7zm2 2v3h3v-3H5zm11-2h2v2h-2v-2zm3 0h2v2h-2v-2zm-3 3h2v2h-2v-2zm3 3h2v2h-2v-2zm-6-3h2v2h-2v-2zm0 3h2v2h-2v-2zm3 3h2v2h-2v-2z"/>
          </svg>
          <div style="text-align: left">
            <strong>请使用{{ payMethod === 'wechat' ? '微信' : '支付宝' }}扫一扫</strong>
            <span style="display: block; font-size: 13px; color: var(--muted); margin-top: 4px">
              扫码后点击下方按钮完成结算并自动打印凭条
            </span>
          </div>
        </div>
      </div>

      <div class="row" style="margin-top: 16px">
        <button class="btn-navy" style="flex: 1" :disabled="paying" @click="$emit('confirm-pay', order, payMethod)">
          {{ paying ? '正在结算中...' : (payMethod === 'medicare' ? '确认医保结算并出票' : '已完成扫码，确认支付') }}
        </button>
        <button class="btn-outline" :disabled="paying" @click="$emit('close')">取消</button>
      </div>
    </div>
  </div>
</template>
