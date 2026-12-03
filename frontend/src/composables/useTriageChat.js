import { reactive, ref } from 'vue'
import { api } from '../api'

const HIGH_RISK_REGEX = /(胸痛|胸口剧痛|压榨性疼痛|呼吸困难|喘不上气|窒息|大出血|吐血|昏迷|意识不清|抽搐|高烧不退伴抽搐|偏瘫)/
const WELCOME_MSG = '您好！我是医路通智能导诊小助手。请描述您的症状或不适部位，我将根据本院科室指南为您推荐挂号科室。'

/**
 * 智能导诊对话与高危急症拦截逻辑
 */
export function useTriageChat({ user, requireAuth, toast, speak }) {
  const newSessionId = () => (typeof crypto !== 'undefined' && crypto.randomUUID ? 'sess-' + crypto.randomUUID() : 'sess-' + Date.now() + '-' + Math.random().toString(36).slice(2, 10))
  const sessionId = ref(newSessionId())
  const chatInput = ref('')
  const chatLoading = ref(false)
  const triageRec = ref(null)
  const clarifyOptions = ref([])
  const selectedClarify = ref([])
  const emergencyAlert = ref('')
  const messages = ref([{ role: 'assistant', content: WELCOME_MSG }])

  function resetTriageSession() {
    sessionId.value = newSessionId()
    triageRec.value = null
    emergencyAlert.value = ''
    clarifyOptions.value = []
    selectedClarify.value = []
    messages.value = [{ role: 'assistant', content: WELCOME_MSG }]
  }

  function toggleClarifyOpt(opt) {
    const idx = selectedClarify.value.indexOf(opt)
    if (idx >= 0) selectedClarify.value.splice(idx, 1)
    else selectedClarify.value.push(opt)
  }

  async function sendChat(quickText) {
    const text = (quickText || chatInput.value).trim()
    if (!text || chatLoading.value) return
    if (!user.value) {
      requireAuth(() => sendChat(text))
      return
    }
    if (HIGH_RISK_REGEX.test(text)) {
      emergencyAlert.value = '检测到急危重症描述，请立即前往【急诊楼 1 楼 · 急诊科】绿色通道就诊，或原地向大厅导医护士求助，切勿在普通门诊排队延误救治！'
      speak('注意，检测到高危急症症状，请立即前往急诊绿色通道或联系导医台！')
    }
    messages.value.push({ role: 'user', content: text })
    if (!quickText) chatInput.value = ''
    clarifyOptions.value = []
    selectedClarify.value = []
    const assistantMsg = reactive({ role: 'assistant', content: '' })
    messages.value.push(assistantMsg)
    chatLoading.value = true

    try {
      await api.streamTriageChat(sessionId.value, text, (chunk) => {
        assistantMsg.content += chunk
      })
      const rec = await api.getTriageRecommend(sessionId.value)
      triageRec.value = rec?.hasRecommendation ? rec : null
      clarifyOptions.value = rec?.needClarify ? (rec.options || []) : []
    } catch (e) {
      try {
        const rec = await api.getTriageRecommend(sessionId.value)
        triageRec.value = rec?.hasRecommendation ? rec : null
        clarifyOptions.value = rec?.needClarify ? (rec.options || []) : []
      } catch {
        // 忽略兜底状态拉取失败，保留原错误提示
      }
      if (!assistantMsg.content) {
        assistantMsg.content = e.message || '导诊请求失败'
      }
    } finally {
      chatLoading.value = false
    }
  }

  function submitClarifyOptions() {
    if (!selectedClarify.value.length) {
      toast('请至少勾选一个症状，或点“以上都没有”')
      return
    }
    const text = '我伴有这些症状：' + selectedClarify.value.join('、')
    selectedClarify.value = []
    clarifyOptions.value = []
    sendChat(text)
  }

  return {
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
  }
}
