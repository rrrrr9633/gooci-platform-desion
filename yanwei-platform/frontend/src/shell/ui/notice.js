import { reactive } from 'vue'

export const notice = reactive({
  toasts: []
})

export function toast(text, kind = 'ok') {
  const id = Date.now() + Math.random()
  notice.toasts.push({ id, text, kind })
  window.setTimeout(() => {
    notice.toasts = notice.toasts.filter((item) => item.id !== id)
  }, 2400)
}
