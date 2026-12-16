// Only data settings may be persisted into a user profile in the shared Host.
export const personalSettings = new Set([
  'ui-settings-general', 'llm-deepseek', 'llm-deepseek-account', 'llm-pi-ai',
  'agent-default-model', 'agent-preset-registry', 'agent-loop',
  'subagent-model-selection-settings', 'session-log-deepseek',
])

export function plainSettings(value) {
  if (!value || typeof value !== 'object') return
  if (Object.hasOwn(value, '__jsExpr')) throw new Error('设置不能包含可执行表达式。')
  for (const child of Object.values(value)) plainSettings(child)
}
