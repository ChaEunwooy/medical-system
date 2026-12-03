import { onUnmounted, ref } from 'vue'

/**
 * 公共终端适老化与隐私安全守护（大字关怀版、语音播报、90s无操作自动退卡）
 */
export function useKioskAccessibility({ user, toast, onIdleLogout }) {
  const elderMode = ref(false)
  const voiceEnabled = ref(true)
  const showIdleWarning = ref(false)
  const idleCountdown = ref(15)

  let idleCheckTimer = null
  let lastActivityAt = Date.now()

  function speak(text) {
    if (!voiceEnabled.value || typeof window === 'undefined' || !window.speechSynthesis) return
    try {
      window.speechSynthesis.cancel()
      const utter = new SpeechSynthesisUtterance(text)
      utter.lang = 'zh-CN'
      utter.rate = 0.95
      window.speechSynthesis.speak(utter)
    } catch {
      // 忽略浏览器语音合成权限限制
    }
  }

  function stopSpeaking() {
    if (typeof window !== 'undefined' && window.speechSynthesis) {
      window.speechSynthesis.cancel()
    }
  }

  function toggleVoice() {
    voiceEnabled.value = !voiceEnabled.value
    if (!voiceEnabled.value) stopSpeaking()
    toast(voiceEnabled.value ? '已开启语音播报引导' : '已关闭语音播报')
  }

  function markUserActivity() {
    lastActivityAt = Date.now()
    if (showIdleWarning.value) {
      showIdleWarning.value = false
      idleCountdown.value = 15
    }
  }

  function startAccessibilityGuards() {
    ;['mousemove', 'keydown', 'touchstart', 'click'].forEach((ev) =>
      window.addEventListener(ev, markUserActivity, { passive: true })
    )
    idleCheckTimer = setInterval(() => {
      if (!user.value) return
      const idleMs = Date.now() - lastActivityAt
      if (idleMs >= 90000 && !showIdleWarning.value) {
        showIdleWarning.value = true
        idleCountdown.value = 15
        speak('长时间未操作，系统即将自动退卡保护您的隐私')
      } else if (showIdleWarning.value) {
        idleCountdown.value -= 1
        if (idleCountdown.value <= 0) onIdleLogout(true)
      }
    }, 1000)
  }

  onUnmounted(() => {
    clearInterval(idleCheckTimer)
    ;['mousemove', 'keydown', 'touchstart', 'click'].forEach((ev) =>
      window.removeEventListener(ev, markUserActivity)
    )
  })

  return {
    elderMode,
    voiceEnabled,
    showIdleWarning,
    idleCountdown,
    speak,
    stopSpeaking,
    toggleVoice,
    markUserActivity,
    startAccessibilityGuards
  }
}
