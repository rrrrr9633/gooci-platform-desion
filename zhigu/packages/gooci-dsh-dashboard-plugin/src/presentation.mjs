// Durable presentation facts come only from successful, authorized tool results.
// The browser resolves these IDs through the current identity before displaying data.
export function dashboardPresentation(name, result) {
  if (!['artifact_create_draft', 'artifact_patch_draft', 'artifact_read'].includes(name)) return null
  const item = result?.version && {
    id: result.artifact?.id ?? result.id,
    versionId: result.version.id,
    version: result.version.version,
    title: result.version.spec.title,
  }
  return { goociDashboard: { items: item ? [item] : result.items, kind: item ? 'artifact' : 'search' } }
}
