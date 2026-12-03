<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { api, clearAuth, getSavedUser, getToken, saveAuth } from './api'
import KioskHeader from './components/KioskHeader.vue'
import BottomNav from './components/BottomNav.vue'
import RegisterHubView from './components/RegisterHubView.vue'
import QueryPrintView from './components/QueryPrintView.vue'
import TriageFloatingWidget from './components/TriageFloatingWidget.vue'
import LoginModal from './components/LoginModal.vue'
import RegistrationSlipModal from './components/RegistrationSlipModal.vue'
import PaymentModal from './components/PaymentModal.vue'
import IdleTimeoutModal from './components/IdleTimeoutModal.vue'
import { INITIAL_PRESCRIPTION_BILLS } from './constants/triageMaps'
import { useTriageChat } from './composables/useTriageChat'
import { useKioskAccessibility } from './composables/useKioskAccessibility'

const mainTab = ref('register') // register | query | triage
const subView = ref('hub') // hub | schedule | pay | queue | cancel | card
const onlyToday = ref(false)

const user = ref(getSavedUser())
const showLoginModal = ref(false)
const authMode = ref('login') // login | register
const loginAccount = ref('')
const loginPassword = ref('')
const loginLoading = ref(false)
let pendingAction = null

const nowText = ref('')
let clockTimer = null

const departments = ref([])
const doctors = ref([])
const schedules = ref([])
const patients = ref([])
const orders = ref([])
const recordMap = reactive({})
const explainMap = reactive({})
const queueMap = reactive({})
const paidSlipOrder = ref(null)
const payingOrder = ref(null)
const payLoading = ref(false)
const pdfPreviewUrl = ref('')
const pdfFrameRef = ref(null)
const proxyBooking = ref(false)
const showFloatingTriage = ref(true)
let queuePollTimer = null

const selectedDeptId = ref('')
const selectedWorkDate = ref('')
const doctorKeyword = ref('')
const selectedPatientId = ref('')
const prescriptionBills = ref(INITIAL_PRESCRIPTION_BILLS.map(b => ({ ...b })))
const onlyAvailable = ref(true)
const showNewPatient = ref(false)
const editingPatientId = ref(null)
const newPatient = reactive({ name: '', idCard: '', gender: 1, age: 30, relation: 'SELF' })

const toastMsg = ref('')
let toastTimer = null

function toast(msg) {
  toastMsg.value = msg
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    toastMsg.value = ''
  }, 3000)
}

const {
  elderMode,
  voiceEnabled,
  showIdleWarning,
  idleCountdown,
  speak,
  stopSpeaking,
  toggleVoice,
  markUserActivity,
  startAccessibilityGuards
} = useKioskAccessibility({
  user,
  toast,
  onIdleLogout: (isTimeout) => handleLogout(isTimeout)
})

const {
  chatInput,
  chatLoading,
  messages,
  triageRec,
  clarifyOptions,
  selectedClarify,
  emergencyAlert,
  resetTriageSession,
  toggleClarifyOpt,
  submitClarifyOptions,
  sendChat
} = useTriageChat({ user, requireAuth, toast, speak })

function updateClock() {
  const d = new Date()
  const pad = n => String(n).padStart(2, '0')
  const weeks = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六']
  nowText.value = `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())} ${weeks[d.getDay()]}`
}

const deptMap = computed(() => Object.fromEntries(departments.value.map(d => [d.id, d])))
const doctorMap = computed(() => Object.fromEntries(doctors.value.map(d => [d.id, d])))
const patientMap = computed(() => Object.fromEntries(patients.value.map(p => [p.id, p])))

const todayStr = computed(() => {
  const d = new Date()
  const pad = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
})

const upcomingDates = computed(() => {
  const weeks = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']
  const pad = n => String(n).padStart(2, '0')
  const countByDate = {}
  schedules.value.forEach((s) => {
    countByDate[s.workDate] = (countByDate[s.workDate] || 0) + 1
  })
  const base = new Date()
  const list = []
  for (let i = 0; i < 7; i++) {
    const d = new Date(base)
    d.setDate(base.getDate() + i)
    const val = `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
    const sub = i === 0 ? '今天' : (i === 1 ? '明天' : weeks[d.getDay()])
    list.push({
      value: val,
      label: `${pad(d.getMonth() + 1)}-${pad(d.getDate())}`,
      sub,
      count: countByDate[val] || 0
    })
  }
  return list
})

const filteredSchedules = computed(() => {
  let list = schedules.value
  if (onlyToday.value) {
    list = list.filter(s => s.workDate === todayStr.value)
  } else if (selectedWorkDate.value) {
    list = list.filter(s => s.workDate === selectedWorkDate.value)
  }
  const kw = doctorKeyword.value.trim().toLowerCase()
  if (kw) {
    list = list.filter((s) => {
      const docName = (doctorMap.value[s.doctorId]?.name || '').toLowerCase()
      const docTitle = (doctorMap.value[s.doctorId]?.title || '').toLowerCase()
      const deptName = (deptMap.value[s.deptId]?.name || '').toLowerCase()
      return docName.includes(kw) || docTitle.includes(kw) || deptName.includes(kw)
    })
  }
  return list
})

const pendingPayOrders = computed(() => orders.value.filter(o => o.status === 0))
const activeQueueOrders = computed(() => orders.value.filter(o => o.status === 1))
const cancelableOrders = computed(() => orders.value.filter(o => o.status === 0 || o.status === 1))
const completedOrders = computed(() => orders.value.filter(o => o.status === 2))

async function loadPublicData() {
  try {
    const [depts, docs] = await Promise.all([api.getDepartments(), api.getDoctors()])
    departments.value = depts
    doctors.value = docs
    await loadSchedules()
  } catch (e) {
    toast(e.message)
  }
}

async function loadSchedules() {
  try {
    schedules.value = await api.getSchedules(selectedDeptId.value || null, onlyAvailable.value)
  } catch (e) {
    toast(e.message)
  }
}

async function loadPrivateData() {
  if (!getToken()) return
  try {
    const [pList, oList] = await Promise.all([api.getPatients(), api.getAppointments()])
    patients.value = pList
    orders.value = oList
    if (pList.length && !selectedPatientId.value) {
      selectedPatientId.value = pList[0].id
    }
  } catch (e) {
    toast(e.message)
  }
}

function requireAuth(fn) {
  if (user.value) {
    fn()
  } else {
    pendingAction = fn
    showLoginModal.value = true
  }
}

function openBusiness(view, isToday = false) {
  requireAuth(async () => {
    onlyToday.value = isToday
    if (view === 'schedule') selectedWorkDate.value = ''
    mainTab.value = 'register'
    subView.value = view
    await loadPrivateData()
    if (view === 'schedule') await loadSchedules()
  })
}

function switchTab(tab) {
  if (tab === 'query') {
    requireAuth(async () => {
      mainTab.value = 'query'
      await loadPrivateData()
    })
    return
  }
  mainTab.value = 'register'
  subView.value = 'hub'
}

async function handleLogin(preset, presetPwd) {
  const account = (preset || loginAccount.value).trim()
  const pwd = presetPwd !== undefined ? presetPwd : loginPassword.value
  if (!account) {
    toast(authMode.value === 'register' ? '请输入11位手机号' : '请输入身份证号或手机号')
    return
  }
  loginLoading.value = true
  try {
    const data = authMode.value === 'register'
      ? await api.register(account, pwd || '123456')
      : await api.login(account, pwd)
    saveAuth(data)
    user.value = { userId: data.userId, role: data.role }
    showLoginModal.value = false
    loginAccount.value = ''
    loginPassword.value = ''
    toast(authMode.value === 'register' ? '注册并登录成功' : '刷卡识别成功')
    speak('身份识别成功，请选择需要办理的业务')
    markUserActivity()
    await loadPrivateData()
    if (pendingAction) {
      const act = pendingAction
      pendingAction = null
      act()
    }
  } catch (e) {
    toast(e.message)
  } finally {
    loginLoading.value = false
  }
}

function onUnauthorizedEvent() {
  user.value = null
  showLoginModal.value = true
  toast('登录已过期，请重新登录')
}

function handleLogout(isTimeout = false) {
  clearAuth()
  user.value = null
  patients.value = []
  orders.value = []
  payingOrder.value = null
  paidSlipOrder.value = null
  showIdleWarning.value = false
  idleCountdown.value = 15
  subView.value = 'hub'
  mainTab.value = 'register'
  resetTriageSession()
  stopSpeaking()
  toast(isTimeout ? '长时间未操作，已为您自动退卡并清空隐私数据' : '已退出当前就诊人账号')
}

function startEditPatient(p) {
  editingPatientId.value = p.id
  newPatient.name = p.name
  newPatient.idCard = ''
  newPatient.gender = p.gender
  newPatient.age = p.age
  newPatient.relation = p.relation
  showNewPatient.value = true
}

function resetPatientForm() {
  editingPatientId.value = null
  newPatient.name = ''
  newPatient.idCard = ''
  newPatient.gender = 1
  newPatient.age = 30
  newPatient.relation = 'SELF'
}

async function handleSavePatient() {
  try {
    if (editingPatientId.value) {
      await api.updatePatient(editingPatientId.value, newPatient)
      toast('修改就诊人成功')
    } else {
      await api.createPatient(newPatient)
      toast('建档绑卡成功')
    }
    showNewPatient.value = false
    resetPatientForm()
    await loadPrivateData()
  } catch (e) {
    toast(e.message)
  }
}

async function handleDeletePatient(id) {
  try {
    await api.deletePatient(id)
    if (selectedPatientId.value === id) selectedPatientId.value = ''
    toast('已解绑该就诊人')
    await loadPrivateData()
  } catch (e) {
    toast(e.message)
  }
}

async function handleBook(scheduleId) {
  if (!selectedPatientId.value) {
    toast('请先建档或选择就诊人')
    return
  }
  try {
    const order = await api.createAppointment(Number(selectedPatientId.value), scheduleId)
    toast(`锁号成功，订单号 ${order.orderNo}，请在 15 分钟内缴费`)
    subView.value = 'pay'
    await Promise.all([loadSchedules(), loadPrivateData()])
  } catch (e) {
    toast(e.message)
  }
}

function handlePay(orderOrNo) {
  if (typeof orderOrNo === 'object' && orderOrNo) {
    payingOrder.value = orderOrNo
    return
  }
  const found = pendingPayOrders.value.find(o => o.orderNo === orderOrNo)
  if (found) payingOrder.value = found
}

function handlePayRx(bill) {
  payingOrder.value = bill
}

function resetRxBills() {
  prescriptionBills.value = INITIAL_PRESCRIPTION_BILLS.map(b => ({ ...b }))
  toast('已重置演示处方及检查缴费单')
}

async function confirmPayOrder(target, payMethod) {
  if (payLoading.value || !target) return
  payLoading.value = true
  try {
    const methodLabel = payMethod === 'medicare' ? '医保结算' : (payMethod === 'wechat' ? '微信支付' : '支付宝支付')
    if (target.billNo) {
      const idx = prescriptionBills.value.findIndex(b => b.id === target.id)
      if (idx >= 0) prescriptionBills.value[idx].paid = true
      payingOrder.value = null
      toast(`${methodLabel}成功！${target.guideTip}`)
      speak(`缴费成功，${target.guideTip}`)
      return
    }
    const order = await api.payAppointment(target.orderNo || target)
    payingOrder.value = null
    const deptName = deptMap.value[order.deptId]?.name || '对应科室'
    const loc = deptMap.value[order.deptId]?.location || '门诊大厅'
    toast(`${methodLabel}成功！候诊序号 ${order.queueNo} 号`)
    speak(`缴费成功，您的候诊序号为${order.queueNo}号，请前往${deptName}${loc}候诊`)
    await loadPrivateData()
    paidSlipOrder.value = order
  } catch (e) {
    toast(e.message)
  } finally {
    payLoading.value = false
  }
}

function printRegistrationSlip(order) {
  if (!order) return
  const deptName = deptMap.value[order.deptId]?.name || '门诊科室'
  const deptLoc = deptMap.value[order.deptId]?.location || '门诊大厅指引处'
  const docName = doctorMap.value[order.doctorId]?.name || '接诊医生'
  const docTitle = doctorMap.value[order.doctorId]?.title || ''
  const patName = patientMap.value[order.patientId]?.name || '就诊人'
  const slotText = order.timeSlot === 'AM' ? '上午' : '下午'
  const printWin = window.open('', '_blank', 'width=420,height=640')
  if (!printWin) {
    toast('请允许浏览器弹出窗口以打印挂号单')
    return
  }
  printWin.document.write(`<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <title>门诊挂号单 - ${order.orderNo}</title>
  <style>
    body { font-family: "Microsoft YaHei", sans-serif; padding: 24px; color: #111827; }
    .slip { max-width: 340px; margin: 0 auto; border: 1px dashed #334155; padding: 18px; }
    h2 { text-align: center; margin: 0 0 4px; font-size: 18px; }
    .sub { text-align: center; font-size: 12px; color: #475569; margin-bottom: 14px; border-bottom: 1px dashed #94a3b8; padding-bottom: 10px; }
    .row { display: flex; justify-content: space-between; margin: 8px 0; font-size: 14px; }
    .queue { text-align: center; margin: 14px 0; padding: 10px; background: #f1f5f9; font-size: 20px; font-weight: 700; }
    .foot { margin-top: 14px; border-top: 1px dashed #94a3b8; padding-top: 10px; font-size: 12px; color: #64748b; text-align: center; }
  </style>
</head>
<body>
  <div class="slip">
    <h2>第一人民医院</h2>
    <div class="sub">门诊挂号凭条（已缴费）</div>
    <div class="row"><span>挂号单号</span><strong>${order.orderNo}</strong></div>
    <div class="row"><span>就诊人</span><strong>${patName}</strong></div>
    <div class="row"><span>挂号科室</span><strong>${deptName}</strong></div>
    <div class="row"><span>诊区位置</span><span>${deptLoc}</span></div>
    <div class="row"><span>接诊医师</span><span>${docName} ${docTitle}</span></div>
    <div class="row"><span>就诊时间</span><span>${order.workDate} ${slotText}</span></div>
    <div class="row"><span>挂号费用</span><strong>￥${order.fee}</strong></div>
    <div class="queue">候诊序号：${order.queueNo || '-'} 号</div>
    <div class="foot">请持本挂号单前往对应诊区候诊叫号<br/>打印时间：${new Date().toLocaleString()}</div>
  </div>
  <script>window.onload = function(){ window.print(); };<\/script>
</body>
</html>`)
  printWin.document.close()
}

async function handleCancel(orderNo) {
  try {
    await api.cancelAppointment(orderNo)
    toast('退号成功，号源已释放')
    await Promise.all([loadSchedules(), loadPrivateData()])
  } catch (e) {
    toast(e.message)
  }
}

async function checkQueue(order) {
  try {
    queueMap[order.orderNo] = await api.getQueueProgress(order.scheduleId, order.queueNo, order.orderNo)
  } catch (e) {
    toast(e.message)
  }
}

async function handleCheckIn(order) {
  try {
    queueMap[order.orderNo] = await api.checkInQueue(order.orderNo)
    toast(`报到成功！请前往 ${deptMap.value[order.deptId]?.location || '对应诊区'} 候诊`)
  } catch (e) {
    toast(e.message)
  }
}

async function handleRequeue(order) {
  try {
    queueMap[order.orderNo] = await api.requeueQueue(order.orderNo)
    toast('已重新报到并排入补叫队列，请留意诊室叫号')
  } catch (e) {
    toast(e.message)
  }
}

async function loadRecordDetail(orderId) {
  try {
    recordMap[orderId] = await api.getMedicalRecord(orderId)
  } catch (e) {
    toast(e.message)
  }
}

async function handleExplainRecord(orderId) {
  try {
    explainMap[orderId] = await api.explainRecord(orderId)
  } catch (e) {
    toast(e.message)
  }
}

function goRecommendedDept() {
  if (!triageRec.value?.deptId) return
  selectedDeptId.value = triageRec.value.deptId
  openBusiness('schedule', false)
}

function handleProxyBook() {
  if (!triageRec.value?.deptId || proxyBooking.value) return
  requireAuth(async () => {
    proxyBooking.value = true
    try {
      await loadPrivateData()
      if (!patients.value.length) {
        toast('请先新增就诊人信息，再为您代理挂号')
        mainTab.value = 'register'
        subView.value = 'card'
        showNewPatient.value = true
        return
      }
      const patientId = Number(selectedPatientId.value || patients.value[0].id)
      selectedPatientId.value = patientId

      const recScheduleId = triageRec.value.recommendedScheduleId
      if (recScheduleId) {
        const order = await api.createAppointment(patientId, Number(recScheduleId))
        toast(`代理锁号成功（订单号 ${order.orderNo}），请确认缴费`)
        mainTab.value = 'register'
        subView.value = 'pay'
        await Promise.all([loadSchedules(), loadPrivateData()])
      } else {
        toast('暂无可直约号源，已为您打开该科室排班列表')
        goRecommendedDept()
      }
    } catch (e) {
      toast(e.message || '代理挂号失败，请自选排班')
      goRecommendedDept()
    } finally {
      proxyBooking.value = false
    }
  })
}

async function printRecordPdf(orderId) {
  try {
    if (pdfPreviewUrl.value) URL.revokeObjectURL(pdfPreviewUrl.value)
    pdfPreviewUrl.value = await api.fetchRecordPdfUrl(orderId)
  } catch (e) {
    toast(e.message)
  }
}

function closePdfPreview() {
  if (pdfPreviewUrl.value) {
    URL.revokeObjectURL(pdfPreviewUrl.value)
    pdfPreviewUrl.value = ''
  }
}

function triggerPdfPrint() {
  try {
    pdfFrameRef.value?.contentWindow?.focus()
    pdfFrameRef.value?.contentWindow?.print()
    toast('已发送至自助机打印队列，请在出纸口取走病历')
    speak('正在为您打印电子病历，请在下方出纸口取走')
  } catch {
    toast('请使用预览右上角打印按钮完成出纸')
  }
}

function printLabReport(report) {
  const win = window.open('', '_blank', 'width=560,height=720')
  if (!win) {
    toast('请允许浏览器弹出窗口以驱动打印')
    return
  }
  const rows = (report.items || [])
    .map(
      (it) => `<tr>
        <td>${it.name}</td>
        <td><strong>${it.value}</strong></td>
        <td>${it.range}</td>
        <td>${it.flag === 'HIGH' ? '↑ 偏高' : it.flag === 'LOW' ? '↓ 偏低' : '正常'}</td>
      </tr>`
    )
    .join('')
  win.document.write(`<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <title>${report.title}</title>
  <style>
    body { font-family: "Microsoft YaHei", sans-serif; padding: 28px; color: #111827; }
    h2 { text-align: center; margin: 0 0 6px; }
    .sub { text-align: center; font-size: 13px; color: #475569; margin-bottom: 16px; }
    .meta { display: flex; justify-content: space-between; font-size: 13px; padding: 8px 0; border-top: 1px solid #cbd5e1; border-bottom: 1px solid #cbd5e1; margin-bottom: 14px; }
    table { width: 100%; border-collapse: collapse; font-size: 13px; }
    th, td { border-bottom: 1px solid #e2e8f0; padding: 8px; text-align: left; }
    th { background: #f8fafc; }
    .foot { margin-top: 20px; font-size: 12px; color: #64748b; text-align: right; }
  </style>
</head>
<body>
  <h2>第一人民医院 · 检验报告单</h2>
  <div class="sub">${report.title}</div>
  <div class="meta">
    <span>就诊人：${report.patientName}</span>
    <span>科室：${report.deptName}（${report.doctorName}）</span>
    <span>报告时间：${report.reportDate}</span>
  </div>
  <table>
    <thead><tr><th>检验项目</th><th>实测结果</th><th>参考范围</th><th>状态</th></tr></thead>
    <tbody>${rows}</tbody>
  </table>
  <div class="foot">本报告仅对本次样本负责 ｜ 打印时间：${new Date().toLocaleString()}</div>
  <script>window.onload = function(){ window.print(); };<\/script>
</body>
</html>`)
  win.document.close()
  speak('正在为您打印检验报告，请在下方出纸口取走')
}

onMounted(async () => {
  updateClock()
  clockTimer = setInterval(updateClock, 1000)
  startAccessibilityGuards()
  window.addEventListener('smart-triage:unauthorized', onUnauthorizedEvent)
  queuePollTimer = setInterval(() => {
    if (user.value && mainTab.value === 'register' && subView.value === 'queue') {
      activeQueueOrders.value.forEach((o) => {
        if (queueMap[o.orderNo]) checkQueue(o)
      })
    }
  }, 10000)
  await loadPublicData()
  await loadPrivateData()
})

onUnmounted(() => {
  window.removeEventListener('smart-triage:unauthorized', onUnauthorizedEvent)
  clearInterval(clockTimer)
  clearInterval(queuePollTimer)
})
</script>

<template>
  <div class="kiosk-shell" :class="{ 'elder-mode': elderMode }">
    <KioskHeader
      :now-text="nowText"
      :user="user"
      :elder-mode="elderMode"
      :voice-enabled="voiceEnabled"
      @go-home="switchTab('register')"
      @login="showLoginModal = true"
      @logout="handleLogout(false)"
      @toggle-elder="elderMode = !elderMode"
      @toggle-voice="toggleVoice"
    />

    <div class="kiosk-workspace">
      <main class="kiosk-main">
        <RegisterHubView
          v-if="mainTab === 'register'"
          v-model:sub-view="subView"
          v-model:selected-patient-id="selectedPatientId"
          v-model:selected-dept-id="selectedDeptId"
          v-model:selected-work-date="selectedWorkDate"
          v-model:doctor-keyword="doctorKeyword"
          v-model:only-available="onlyAvailable"
          v-model:show-new-patient="showNewPatient"
          :only-today="onlyToday"
          :upcoming-dates="upcomingDates"
          :patients="patients"
          :departments="departments"
          :filtered-schedules="filteredSchedules"
          :pending-pay-orders="pendingPayOrders"
          :prescription-bills="prescriptionBills"
          :active-queue-orders="activeQueueOrders"
          :cancelable-orders="cancelableOrders"
          :dept-map="deptMap"
          :doctor-map="doctorMap"
          :patient-map="patientMap"
          :queue-map="queueMap"
          :editing-patient-id="editingPatientId"
          :new-patient="newPatient"
          @open-business="openBusiness"
          @switch-triage="switchTab('triage')"
          @load-schedules="loadSchedules"
          @book="handleBook"
          @pay="handlePay"
          @pay-rx="handlePayRx"
          @reset-rx="resetRxBills"
          @check-queue="checkQueue"
          @check-in="handleCheckIn"
          @requeue="handleRequeue"
          @open-slip="paidSlipOrder = $event"
          @cancel-order="handleCancel"
          @reset-patient-form="resetPatientForm"
          @save-patient="handleSavePatient"
          @edit-patient="startEditPatient"
          @delete-patient="handleDeletePatient"
        />

        <QueryPrintView
          v-else-if="mainTab === 'query'"
          :completed-orders="completedOrders"
          :orders="orders"
          :dept-map="deptMap"
          :doctor-map="doctorMap"
          :patient-map="patientMap"
          :record-map="recordMap"
          :explain-map="explainMap"
          @refresh="loadPrivateData"
          @load-record="loadRecordDetail"
          @explain-record="handleExplainRecord"
          @print-pdf="printRecordPdf"
          @print-lab="printLabReport"
          @open-slip="paidSlipOrder = $event"
        />
      </main>

      <TriageFloatingWidget
        v-if="mainTab === 'register' && subView === 'hub'"
        :open="showFloatingTriage"
        v-model:chat-input="chatInput"
        :messages="messages"
        :clarify-options="clarifyOptions"
        :selected-clarify="selectedClarify"
        :triage-rec="triageRec"
        :emergency-alert="emergencyAlert"
        :proxy-booking="proxyBooking"
        :chat-loading="chatLoading"
        @toggle-open="showFloatingTriage = !showFloatingTriage"
        @close="showFloatingTriage = false"
        @toggle-clarify="toggleClarifyOpt"
        @submit-clarify="submitClarifyOptions"
        @send-chat="sendChat"
        @reset-session="resetTriageSession"
        @proxy-book="handleProxyBook"
        @go-recommended-dept="goRecommendedDept"
      />
    </div>

    <BottomNav :main-tab="mainTab" @switch-tab="switchTab" />

    <LoginModal
      :visible="showLoginModal"
      :auth-mode="authMode"
      v-model:login-account="loginAccount"
      v-model:login-password="loginPassword"
      :login-loading="loginLoading"
      @close="showLoginModal = false"
      @toggle-mode="authMode = authMode === 'login' ? 'register' : 'login'"
      @submit="handleLogin"
    />

    <RegistrationSlipModal
      :order="paidSlipOrder"
      :dept-map="deptMap"
      :doctor-map="doctorMap"
      :patient-map="patientMap"
      @close="paidSlipOrder = null"
      @print="printRegistrationSlip"
      @go-queue="paidSlipOrder = null; mainTab = 'register'; subView = 'queue'"
    />

    <PaymentModal
      :order="payingOrder"
      :dept-map="deptMap"
      :doctor-map="doctorMap"
      :patient-map="patientMap"
      :paying="payLoading"
      @close="payingOrder = null"
      @confirm-pay="confirmPayOrder"
    />

    <IdleTimeoutModal
      :visible="showIdleWarning"
      :countdown="idleCountdown"
      @stay="markUserActivity"
      @logout="handleLogout(false)"
    />

    <div v-if="pdfPreviewUrl" class="modal-mask" @click.self="closePdfPreview">
      <div class="modal-card" style="width: 820px; max-width: 95vw">
        <div class="row" style="justify-content: space-between; margin-bottom: 12px">
          <h3 style="margin: 0">门诊电子病历打印预览</h3>
          <div class="row" style="gap: 8px">
            <button class="btn-navy" @click="triggerPdfPrint">确认打印出纸</button>
            <button class="btn-outline" @click="closePdfPreview">关闭</button>
          </div>
        </div>
        <iframe ref="pdfFrameRef" :src="pdfPreviewUrl" style="width: 100%; height: 68vh; border: 1px solid var(--border); border-radius: 8px" />
      </div>
    </div>

    <div v-if="toastMsg" class="toast">{{ toastMsg }}</div>
  </div>
</template>
