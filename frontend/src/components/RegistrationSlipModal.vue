<script setup>
import { getLocationGuide } from '../constants/triageMaps'

defineProps({
  order: { type: Object, default: null },
  deptMap: { type: Object, required: true },
  doctorMap: { type: Object, required: true },
  patientMap: { type: Object, required: true }
})

defineEmits(['close', 'print', 'go-queue'])
</script>

<template>
  <div v-if="order" class="modal-mask" @click.self="$emit('close')">
    <div class="modal-card">
      <div class="row" style="justify-content: space-between; margin-bottom: 10px">
        <h3 style="margin: 0">挂号成功 · 门诊挂号单</h3>
        <span class="tag">已缴费</span>
      </div>
      <div class="biz-meta" style="background: #f8fafc; padding: 14px; border-radius: 8px; border: 1px dashed #cbd5e1; margin-bottom: 14px; line-height: 1.9">
        <div><strong>挂号单号：</strong>{{ order.orderNo }}</div>
        <div><strong>就诊人：</strong>{{ patientMap[order.patientId]?.name || '本人' }}</div>
        <div><strong>挂号科室：</strong>{{ deptMap[order.deptId]?.name }}（{{ deptMap[order.deptId]?.location }}）</div>
        <div><strong>路线指引：</strong><span style="color: var(--forest); font-weight: 600">{{ getLocationGuide(deptMap[order.deptId]?.location) }}</span></div>
        <div><strong>接诊医生：</strong>{{ doctorMap[order.doctorId]?.name }} {{ doctorMap[order.doctorId]?.title }}</div>
        <div><strong>就诊时间：</strong>{{ order.workDate }} {{ order.timeSlot === 'AM' ? '上午' : '下午' }}</div>
        <div><strong>候诊序号：</strong><strong style="color: var(--navy); font-size: 16px">{{ order.queueNo }} 号</strong></div>
        <div><strong>挂号费用：</strong>￥{{ order.fee }}</div>
      </div>
      <div class="row">
        <button class="btn-navy" style="flex: 1" @click="$emit('print', order)">打印挂号单</button>
        <button class="btn-outline" @click="$emit('go-queue')">去取号/报到</button>
        <button class="btn-outline" @click="$emit('close')">关闭</button>
      </div>
    </div>
  </div>
</template>
