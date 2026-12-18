// 仅控制本次上线入口，不改变后端的双产品授权协议。
export const zhiguEnabled = false
export const isReleasedApp = code => zhiguEnabled || code !== 'AI_ZHIGU'
export const aiApps = zhiguEnabled ? { ZHIGU: '智谷 AI', CLASSIC: '经典 AI' } : { CLASSIC: '经典 AI' }
export const aiLabels = zhiguEnabled
  ? { OFF: '未配置', ZHIGU: '仅智谷 AI', CLASSIC: '仅经典 AI', BOTH: '两端开通' }
  : { OFF: '未开通', CLASSIC: '经典 AI' }

function validatePolicy(policy) {
  if (!['OFF', 'CLASSIC', 'ZHIGU', 'BOTH'].includes(policy?.service) || !Array.isArray(policy.rules)
      || policy.rules.some(rule => !['CLASSIC', 'ZHIGU'].includes(rule?.version)
        || ![rule.version, 'BOTH'].includes(policy.service))) {
    throw new Error('AI 授权格式不匹配')
  }
}

export function editablePolicy(policy) {
  validatePolicy(policy)
  if (zhiguEnabled) return policy
  return {
    service: ['CLASSIC', 'BOTH'].includes(policy.service) ? 'CLASSIC' : 'OFF',
    rules: policy.rules.filter(rule => rule.version === 'CLASSIC')
  }
}

// POST 是全量替换：以提交前重新读取的策略为准，保留隐藏产品的开通状态（包括零规则）与原规则。
export function mergePolicy(current, draft) {
  validatePolicy(current)
  validatePolicy(draft)
  if (!Object.hasOwn(aiLabels, draft.service)) throw new Error('当前版本不支持此开通选项')
  if (zhiguEnabled || !['ZHIGU', 'BOTH'].includes(current.service)) return draft
  return {
    service: draft.service === 'CLASSIC' ? 'BOTH' : 'ZHIGU',
    rules: [...draft.rules, ...current.rules.filter(rule => rule.version === 'ZHIGU')]
  }
}
