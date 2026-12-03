<script setup>
import { ref } from 'vue'
import { LAB_REPORTS, statusTextMap } from '../constants/triageMaps'

defineProps({
  completedOrders: { type: Array, required: true },
  orders: { type: Array, required: true },
  deptMap: { type: Object, required: true },
  doctorMap: { type: Object, required: true },
  patientMap: { type: Object, default: () => ({}) },
  recordMap: { type: Object, required: true },
  explainMap: { type: Object, required: true }
})

defineEmits(['refresh', 'load-record', 'explain-record', 'print-pdf', 'print-lab', 'open-slip'])

const openLabMap = ref({})
const labExplainMap = ref({})

function toggleLabDetail(id) {
  openLabMap.value[id] = !openLabMap.value[id]
}

function toggleLabExplain(id) {
  labExplainMap.value[id] = !labExplainMap.value[id]
}
</script>

<template>
  <section>
    <div class="section-bar">
      <div class="section-bar-left">
        <h2>打印与查询</h2>
      </div>
      <button class="btn-outline" @click="$emit('refresh')">刷新记录</button>
    </div>

    <div class="panel-box" style="margin-bottom: 20px">
      <h3 style="margin: 0 0 14px">电子病历打印</h3>
      <div v-if="completedOrders.length === 0" class="biz-meta">暂无已就诊电子病历</div>
      <div v-else class="cards-2">
        <div v-for="o in completedOrders" :key="o.id" class="biz-card">
          <div class="row" style="justify-content: space-between; margin-bottom: 8px">
            <h4 style="margin: 0">{{ deptMap[o.deptId]?.name }} · {{ doctorMap[o.doctorId]?.name }}</h4>
            <span v-if="patientMap[o.patientId]" class="patient-badge">就诊人：{{ patientMap[o.patientId].name }}</span>
          </div>
          <div class="biz-meta">
            就诊日期：{{ o.workDate }} ｜ 订单号：{{ o.orderNo }}
          </div>
          <div v-if="recordMap[o.id]" class="biz-meta" style="background: #fff; padding: 10px; border: 1px solid var(--border); border-radius: 6px">
            <strong>主诉：</strong>{{ recordMap[o.id].chiefComplaint }}<br />
            <strong>诊断：</strong>{{ recordMap[o.id].diagnosis }}<br />
            <strong>医嘱：</strong>{{ recordMap[o.id].advice }}
          </div>
          <div v-if="explainMap[o.id]" class="biz-meta" style="background: #f0fdf4; padding: 10px; border: 1px solid #bbf7d0; border-radius: 6px; white-space: pre-wrap">
            {{ explainMap[o.id] }}
          </div>
          <div class="row">
            <button class="btn-outline" @click="$emit('load-record', o.id)">查看病历</button>
            <button class="btn-outline" @click="$emit('explain-record', o.id)">AI 解读医嘱</button>
            <button class="btn-navy" @click="$emit('print-pdf', o.id)">打印电子病历</button>
          </div>
        </div>
      </div>
    </div>

    <div class="panel-box" style="margin-bottom: 20px">
      <h3 style="margin: 0 0 14px">检验 / 检查报告查询</h3>
      <div class="cards-2">
        <div v-for="r in LAB_REPORTS" :key="r.id" class="biz-card">
          <div class="row" style="justify-content: space-between; margin-bottom: 8px">
            <h4 style="margin: 0">{{ r.title }}</h4>
            <div class="row" style="gap: 6px">
              <span class="patient-badge">就诊人：{{ r.patientName }}</span>
              <span class="tag" :class="r.hasAbnormal ? 'danger' : ''">{{ r.summaryStatus }}</span>
            </div>
          </div>
          <div class="biz-meta">
            开单科室：{{ r.deptName }}（{{ r.doctorName }}） ｜ 报告时间：{{ r.reportDate }}
          </div>
          <div v-if="openLabMap[r.id]" class="lab-table-wrap">
            <table class="lab-table">
              <thead>
                <tr>
                  <th>检验项目</th>
                  <th>实测结果</th>
                  <th>参考范围</th>
                  <th>状态</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(it, idx) in r.items" :key="idx">
                  <td>{{ it.name }}</td>
                  <td><strong :class="it.flag === 'HIGH' ? 'flag-high' : (it.flag === 'LOW' ? 'flag-low' : '')">{{ it.value }}</strong></td>
                  <td>{{ it.range }}</td>
                  <td>
                    <span v-if="it.flag === 'HIGH'" class="flag-badge high">↑ 偏高</span>
                    <span v-else-if="it.flag === 'LOW'" class="flag-badge low">↓ 偏低</span>
                    <span v-else class="flag-badge normal">正常</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-if="labExplainMap[r.id]" class="biz-meta" style="background: #f0fdf4; padding: 10px; border: 1px solid #bbf7d0; border-radius: 6px; white-space: pre-wrap">
            {{ r.aiExplain }}
          </div>
          <div class="row">
            <button class="btn-outline" @click="toggleLabDetail(r.id)">
              {{ openLabMap[r.id] ? '收起报告明细' : '查看报告明细' }}
            </button>
            <button class="btn-outline" @click="toggleLabExplain(r.id)">
              {{ labExplainMap[r.id] ? '收起 AI 解读' : 'AI 解读异常指标' }}
            </button>
            <button class="btn-navy" @click="$emit('print-lab', r)">打印检验报告</button>
          </div>
        </div>
      </div>
    </div>

    <div class="panel-box">
      <h3 style="margin: 0 0 14px">全部挂号历史</h3>
      <div v-if="orders.length === 0" class="biz-meta">暂无挂号记录</div>
      <div v-else class="cards-2">
        <div v-for="o in orders" :key="o.id" class="biz-card">
          <div class="row" style="justify-content: space-between; margin-bottom: 8px">
            <h4 style="margin: 0">{{ deptMap[o.deptId]?.name }} · {{ doctorMap[o.doctorId]?.name }}</h4>
            <div class="row" style="gap: 6px">
              <span v-if="patientMap[o.patientId]" class="patient-badge">就诊人：{{ patientMap[o.patientId].name }}</span>
              <span class="tag" :class="statusTextMap[o.status]?.cls">{{ statusTextMap[o.status]?.text }}</span>
            </div>
          </div>
          <div class="biz-meta">
            订单号：{{ o.orderNo }}<br />
            就诊时间：{{ o.workDate }} {{ o.timeSlot === 'AM' ? '上午' : '下午' }} ｜ 费用：￥{{ o.fee }}
            <span v-if="o.queueNo"> ｜ 序号：{{ o.queueNo }} 号</span>
          </div>
          <div v-if="o.status === 1 || o.status === 2" class="row" style="margin-top: 8px">
            <button class="btn-outline" @click="$emit('open-slip', o)">打印挂号单</button>
          </div>
        </div>
      </div>
    </div>
  </section>
</template>
