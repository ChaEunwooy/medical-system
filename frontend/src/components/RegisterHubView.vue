<script setup>
import { getLocationGuide, relationTextMap, statusTextMap } from '../constants/triageMaps'

defineProps({
  subView: { type: String, required: true },
  onlyToday: { type: Boolean, default: false },
  patients: { type: Array, required: true },
  departments: { type: Array, required: true },
  filteredSchedules: { type: Array, required: true },
  pendingPayOrders: { type: Array, required: true },
  prescriptionBills: { type: Array, default: () => [] },
  activeQueueOrders: { type: Array, required: true },
  cancelableOrders: { type: Array, required: true },
  deptMap: { type: Object, required: true },
  doctorMap: { type: Object, required: true },
  patientMap: { type: Object, default: () => ({}) },
  queueMap: { type: Object, required: true },
  selectedPatientId: { type: [String, Number], default: '' },
  selectedDeptId: { type: [String, Number], default: '' },
  selectedWorkDate: { type: String, default: '' },
  upcomingDates: { type: Array, default: () => [] },
  doctorKeyword: { type: String, default: '' },
  onlyAvailable: { type: Boolean, default: true },
  showNewPatient: { type: Boolean, default: false },
  editingPatientId: { type: [String, Number, null], default: null },
  newPatient: { type: Object, required: true }
})

defineEmits([
  'update:subView',
  'update:selectedPatientId',
  'update:selectedDeptId',
  'update:selectedWorkDate',
  'update:doctorKeyword',
  'update:onlyAvailable',
  'update:showNewPatient',
  'open-business',
  'switch-triage',
  'load-schedules',
  'book',
  'pay',
  'pay-rx',
  'reset-rx',
  'check-queue',
  'check-in',
  'requeue',
  'open-slip',
  'cancel-order',
  'reset-patient-form',
  'save-patient',
  'edit-patient',
  'delete-patient'
])
</script>

<template>
  <!-- 首页大厅 -->
  <template v-if="subView === 'hub'">
    <div class="section-bar">
      <div class="section-bar-left">
        <h2>看病挂号</h2>
      </div>
    </div>

    <div class="kiosk-grid">
      <div class="left-stack">
        <div class="hero-card navy" @click="$emit('open-business', 'schedule', true)">
          <div class="hero-card-top">
            <div class="hero-icon-box">
              <svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M4 4v5a6 6 0 0 0 12 0V4"/>
                <path d="M10 15v3a4 4 0 0 0 8 0v-3"/>
                <circle cx="18" cy="12" r="2"/>
              </svg>
            </div>
            <div>
              <h3>当日挂号</h3>
              <p>今天现场看病 · 实时查看各科室今日余号并挂号</p>
            </div>
          </div>
          <div class="hero-card-foot">
            <span>全院门诊科室号源实时同步，支持医保统筹结算</span>
            <button class="btn-white">立即挂号</button>
          </div>
        </div>

        <div class="hero-card forest" @click="$emit('open-business', 'schedule', false)">
          <div class="hero-card-top">
            <div class="hero-icon-box">
              <svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <rect x="3" y="4" width="18" height="18" rx="2"/>
                <path d="M16 2v4M8 2v4M3 10h18"/>
              </svg>
            </div>
            <div>
              <h3>预约挂号</h3>
              <p>提前预约未来 7 天普通号与专家号</p>
            </div>
          </div>
          <div class="hero-card-foot">
            <span>按科室与日期筛选出诊专家，锁号后 15 分钟内缴费</span>
            <button class="btn-white">选择日期</button>
          </div>
        </div>
      </div>

      <div class="right-grid">
        <div class="mini-card orange" @click="$emit('open-business', 'pay')">
          <div>
            <div class="mini-icon orange">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <rect x="2" y="5" width="20" height="14" rx="2"/>
                <circle cx="16" cy="12" r="1.5"/>
              </svg>
            </div>
            <h4>门诊缴费</h4>
            <p>挂号费、处方及检查费结算</p>
          </div>
          <span class="mini-link orange">刷卡 / 扫码缴费</span>
        </div>

        <div class="mini-card blue" @click="$emit('open-business', 'queue')">
          <div>
            <div class="mini-icon blue">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M5 13l4 4L19 7" stroke-linecap="round" stroke-linejoin="round"/>
              </svg>
            </div>
            <h4>取号 / 报到</h4>
            <p>线上预约取号、分诊签到排队</p>
          </div>
          <span class="mini-link blue">扫码取号报到</span>
        </div>

        <div class="mini-card slate" @click="$emit('open-business', 'cancel')">
          <div>
            <div class="mini-icon slate">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M9 14l-4-4 4-4"/>
                <path d="M5 10h11a4 4 0 0 1 0 8h-1"/>
              </svg>
            </div>
            <h4>退号 / 退费</h4>
            <p>开诊前自助取消挂号并原路退费</p>
          </div>
          <span class="mini-link slate">办理退号退款</span>
        </div>

        <div class="mini-card navy" @click="$emit('open-business', 'card')">
          <div>
            <div class="mini-icon slate">
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <rect x="3" y="5" width="18" height="14" rx="2"/>
                <path d="M7 10h4M7 14h10"/>
              </svg>
            </div>
            <h4>建档 / 绑卡</h4>
            <p>首次来院建档、医保卡关联与家人绑定</p>
          </div>
          <span class="mini-link slate">身份证一键建档</span>
        </div>
      </div>
    </div>
  </template>

  <!-- 子业务 1：当日/预约挂号 -->
  <div v-else-if="subView === 'schedule'" class="panel-box">
    <div class="section-bar">
      <div class="section-bar-left">
        <button class="btn-back" @click="$emit('update:subView', 'hub')">← 返回</button>
        <h2>{{ onlyToday ? '当日挂号' : '预约挂号' }}</h2>
      </div>
    </div>

    <div class="row" style="margin-bottom: 16px">
      <strong>就诊人：</strong>
      <select :value="selectedPatientId" @change="$emit('update:selectedPatientId', Number($event.target.value))">
        <option v-for="p in patients" :key="p.id" :value="p.id">
          {{ p.name }}（{{ relationTextMap[p.relation] || p.relation }} · {{ p.idCard }}）
        </option>
      </select>
      <strong>科室：</strong>
      <select :value="selectedDeptId" @change="$emit('update:selectedDeptId', $event.target.value); $emit('load-schedules')">
        <option value="">全部科室</option>
        <option v-for="d in departments" :key="d.id" :value="d.id">{{ d.name }}</option>
      </select>
      <input
        :value="doctorKeyword"
        placeholder="搜索医生姓名或科室..."
        style="width: 210px"
        @input="$emit('update:doctorKeyword', $event.target.value)"
      />
      <button v-if="doctorKeyword" class="btn-outline" style="padding: 8px 12px" @click="$emit('update:doctorKeyword', '')">
        清空
      </button>
      <label class="row" style="cursor: pointer">
        <input
          type="checkbox"
          :checked="onlyAvailable"
          @change="$emit('update:onlyAvailable', $event.target.checked); $emit('load-schedules')"
        />
        仅看有号
      </label>
    </div>

    <div v-if="!onlyToday && upcomingDates.length" class="date-strip">
      <button
        type="button"
        class="date-chip"
        :class="{ active: !selectedWorkDate }"
        @click="$emit('update:selectedWorkDate', '')"
      >
        <strong>全部日期</strong>
        <span>近 7 天排班</span>
      </button>
      <button
        v-for="d in upcomingDates"
        :key="d.value"
        type="button"
        class="date-chip"
        :class="{ active: selectedWorkDate === d.value, empty: d.count === 0 }"
        @click="$emit('update:selectedWorkDate', d.value)"
      >
        <strong>{{ d.label }} · {{ d.sub }}</strong>
        <span>{{ d.count > 0 ? `${d.count} 个排班` : '暂无排班' }}</span>
      </button>
    </div>

    <div v-if="filteredSchedules.length === 0" class="biz-meta">当前筛选条件下暂无排班</div>
    <div v-else class="cards-2">
      <div v-for="s in filteredSchedules" :key="s.id" class="biz-card">
        <div class="row" style="justify-content: space-between; margin-bottom: 8px">
          <h4 style="margin: 0">{{ doctorMap[s.doctorId]?.name }} · {{ doctorMap[s.doctorId]?.title }}</h4>
          <span class="tag">余号 {{ s.availableQuota }}/{{ s.totalQuota }}</span>
        </div>
        <div class="biz-meta">
          科室：{{ deptMap[s.deptId]?.name }}（{{ deptMap[s.deptId]?.location }}）<br />
          时间：{{ s.workDate }} {{ s.timeSlot === 'AM' ? '上午' : '下午' }} ｜ 挂号费：￥{{ doctorMap[s.doctorId]?.fee }}
        </div>
        <button class="btn-navy" :disabled="s.availableQuota <= 0" @click="$emit('book', s.id)">
          {{ s.availableQuota > 0 ? '立即挂号' : '已约满' }}
        </button>
      </div>
    </div>
  </div>

  <!-- 子业务 2：门诊缴费 -->
  <div v-else-if="subView === 'pay'" class="panel-box">
    <div class="section-bar">
      <div class="section-bar-left">
        <button class="btn-back" @click="$emit('update:subView', 'hub')">← 返回</button>
        <h2>门诊缴费</h2>
      </div>
    </div>

    <h3 style="margin: 0 0 12px; font-size: 16px; color: var(--navy)">待缴挂号锁号单</h3>
    <div v-if="pendingPayOrders.length === 0" class="biz-meta" style="margin-bottom: 20px">暂无待缴费挂号单</div>
    <div v-else class="cards-2" style="margin-bottom: 22px">
      <div v-for="o in pendingPayOrders" :key="o.id" class="biz-card">
        <div class="row" style="justify-content: space-between; margin-bottom: 8px">
          <h4 style="margin: 0">{{ deptMap[o.deptId]?.name }} · {{ doctorMap[o.doctorId]?.name }}</h4>
          <span v-if="patientMap[o.patientId]" class="patient-badge">就诊人：{{ patientMap[o.patientId].name }}</span>
        </div>
        <div class="biz-meta">
          订单号：{{ o.orderNo }}<br />
          就诊时间：{{ o.workDate }} {{ o.timeSlot === 'AM' ? '上午' : '下午' }}<br />
          应缴金额：<strong style="font-size: 18px; color: var(--navy)">￥{{ o.fee }}</strong>
        </div>
        <button class="btn-navy" @click="$emit('pay', o)">去收银台结算</button>
      </div>
    </div>

    <h3 style="margin: 0 0 12px; font-size: 16px; color: var(--navy)">待缴处方药费与检验检查单</h3>
    <div class="cards-2">
      <div v-for="b in prescriptionBills" :key="b.id" class="biz-card">
        <div class="row" style="justify-content: space-between; margin-bottom: 8px">
          <h4 style="margin: 0">{{ b.title }}</h4>
          <div class="row" style="gap: 6px">
            <span class="patient-badge">就诊人：{{ b.patientName }}</span>
            <span class="tag" :class="b.paid ? '' : 'warn'">{{ b.paid ? '已缴费' : '待缴费' }}</span>
          </div>
        </div>
        <div class="biz-meta" style="margin-bottom: 8px">
          开单科室：{{ b.deptName }}（{{ b.doctorName }}） ｜ 单号：{{ b.billNo }}
        </div>
        <div class="pay-rx-items">
          <div v-for="(it, idx) in b.items" :key="idx" class="pay-rx-item">
            <span>{{ it.name }} {{ it.qty }}</span>
            <span>￥{{ it.amount.toFixed(2) }}</span>
          </div>
        </div>
        <div v-if="b.paid" class="location-guide-tip" style="margin-top: 8px">
          ✓ {{ b.guideTip }}
        </div>
        <div v-else class="row" style="justify-content: space-between; margin-top: 10px">
          <strong style="font-size: 18px; color: var(--navy)">合计：￥{{ b.fee.toFixed(2) }}</strong>
          <button class="btn-navy" @click="$emit('pay-rx', b)">去收银台结算</button>
        </div>
      </div>
    </div>
  </div>

  <!-- 子业务 3：取号/报到 -->
  <div v-else-if="subView === 'queue'" class="panel-box">
    <div class="section-bar">
      <div class="section-bar-left">
        <button class="btn-back" @click="$emit('update:subView', 'hub')">← 返回</button>
        <h2>取号 / 报到候诊</h2>
      </div>
    </div>
    <div v-if="activeQueueOrders.length === 0" class="biz-meta">暂无已缴费待就诊订单</div>
    <div v-else class="cards-2">
      <div v-for="o in activeQueueOrders" :key="o.id" class="biz-card">
        <div class="row" style="justify-content: space-between; margin-bottom: 8px">
          <h4 style="margin: 0">{{ deptMap[o.deptId]?.name }} · {{ doctorMap[o.doctorId]?.name }}</h4>
          <span v-if="patientMap[o.patientId]" class="patient-badge">就诊人：{{ patientMap[o.patientId].name }}</span>
        </div>
        <div class="biz-meta">
          诊室位置：{{ deptMap[o.deptId]?.location }}<br />
          我的序号：<strong>{{ o.queueNo }} 号</strong>
        </div>
        <div class="location-guide-tip">
          路线指引：{{ getLocationGuide(deptMap[o.deptId]?.location) }}
        </div>
        <div v-if="queueMap[o.orderNo]" class="queue-progress-box">
          <div class="biz-meta" style="color: var(--navy); font-weight: 700; margin-bottom: 6px">
            状态：{{ queueMap[o.orderNo].missed ? '已过号' : (queueMap[o.orderNo].checkedIn ? '已签到候诊' : '未报到') }} ｜
            当前叫号：{{ queueMap[o.orderNo].currentCallingNo }} 号 ｜ 前方等待：{{ queueMap[o.orderNo].waitingAhead }} 人
          </div>
          <div class="queue-eta-row">
            <span>预计候诊：约 {{ Math.max(1, (queueMap[o.orderNo].waitingAhead || 0) * 6) }} 分钟</span>
            <span class="queue-sync-dot">● 已开启实时同步</span>
          </div>
        </div>
        <div class="row">
          <button v-if="queueMap[o.orderNo]?.missed" class="btn-navy" @click="$emit('requeue', o)">
            过号重新报到
          </button>
          <button v-else class="btn-navy" @click="$emit('check-in', o)">
            {{ queueMap[o.orderNo]?.checkedIn ? '已报到 ✓' : '点击取号报到' }}
          </button>
          <button class="btn-outline" @click="$emit('check-queue', o)">刷新叫号进度</button>
          <button class="btn-outline" @click="$emit('open-slip', o)">打印挂号单</button>
        </div>
      </div>
    </div>
  </div>

  <!-- 子业务 4：退号/退费 -->
  <div v-else-if="subView === 'cancel'" class="panel-box">
    <div class="section-bar">
      <div class="section-bar-left">
        <button class="btn-back" @click="$emit('update:subView', 'hub')">← 返回</button>
        <h2>退号 / 退费</h2>
      </div>
    </div>
    <div v-if="cancelableOrders.length === 0" class="biz-meta">暂无可退号订单</div>
    <div v-else class="cards-2">
      <div v-for="o in cancelableOrders" :key="o.id" class="biz-card">
        <div class="row" style="justify-content: space-between; margin-bottom: 8px">
          <h4 style="margin: 0">{{ deptMap[o.deptId]?.name }} · {{ doctorMap[o.doctorId]?.name }}</h4>
          <div class="row" style="gap: 6px">
            <span v-if="patientMap[o.patientId]" class="patient-badge">就诊人：{{ patientMap[o.patientId].name }}</span>
            <span class="tag" :class="statusTextMap[o.status]?.cls">{{ statusTextMap[o.status]?.text }}</span>
          </div>
        </div>
        <div class="biz-meta">
          订单号：{{ o.orderNo }}<br />
          时间：{{ o.workDate }} {{ o.timeSlot === 'AM' ? '上午' : '下午' }} ｜ 金额：￥{{ o.fee }}
        </div>
        <button class="btn-danger" @click="$emit('cancel-order', o.orderNo)">确认退号</button>
      </div>
    </div>
  </div>

  <!-- 子业务 5：建档/绑卡 -->
  <div v-else-if="subView === 'card'" class="panel-box">
    <div class="section-bar">
      <div class="section-bar-left">
        <button class="btn-back" @click="$emit('update:subView', 'hub')">← 返回</button>
        <h2>建档 / 绑卡</h2>
      </div>
      <div class="row">
        <button class="btn-navy" @click="$emit('reset-patient-form'); $emit('update:showNewPatient', !showNewPatient)">
          {{ showNewPatient ? '收起表单' : '+ 新增就诊人' }}
        </button>
      </div>
    </div>

    <div v-if="showNewPatient" class="row" style="margin-bottom: 18px; padding: 16px; background: #f8fafc; border-radius: 8px">
      <input v-model="newPatient.name" placeholder="姓名" />
      <input v-model="newPatient.idCard" placeholder="18位身份证号" />
      <input v-model.number="newPatient.age" type="number" placeholder="年龄" style="width: 85px" />
      <select v-model.number="newPatient.gender">
        <option :value="1">男</option>
        <option :value="2">女</option>
      </select>
      <select v-model="newPatient.relation">
        <option value="SELF">本人</option>
        <option value="PARENT">父母</option>
        <option value="CHILD">子女</option>
        <option value="SPOUSE">配偶</option>
      </select>
      <button class="btn-navy" @click="$emit('save-patient')">{{ editingPatientId ? '更新信息' : '保存建档' }}</button>
    </div>

    <div class="cards-2">
      <div v-for="p in patients" :key="p.id" class="biz-card">
        <h4>{{ p.name }} <span class="tag">{{ relationTextMap[p.relation] || p.relation }}</span></h4>
        <div class="biz-meta">
          身份证号：{{ p.idCard }}<br />
          性别：{{ p.gender === 1 ? '男' : '女' }} ｜ 年龄：{{ p.age }} 岁
        </div>
        <div class="row">
          <button class="btn-outline" @click="$emit('edit-patient', p)">修改</button>
          <button class="btn-danger" @click="$emit('delete-patient', p.id)">解绑</button>
        </div>
      </div>
    </div>
  </div>
</template>
