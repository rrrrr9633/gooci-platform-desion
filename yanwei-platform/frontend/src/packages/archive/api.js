import http from '../../api/http'

export const archiveApi = {
  tree: () => http.get('/archive/tree'),
  docs: (params) => http.get('/archive/docs', { params }),
  doc: (id) => http.get(`/archive/docs/${id}`),
  createDoc: (body) => http.post('/archive/docs', body),
  voidDoc: (id) => http.put(`/archive/docs/${id}/void`),
  printItems: () => http.get('/archive/print-items'),
  printAdd: (docIds) => http.post('/archive/print-items', { docIds }),
  printCopies: (id, copies) => http.patch(`/archive/print-items/${id}`, { copies }),
  printRemove: (id) => http.delete(`/archive/print-items/${id}`),
  printSubmit: () => http.post('/archive/print-items/submit'),
  acl: () => http.get('/archive/acl'),
  saveAcl: (body) => http.put('/archive/acl', body),
  addGrant: () => http.post('/archive/acl/grants'),
  fillTpls: (params) => http.get('/archive/fill/tpls', { params }),
  fillDocs: (params) => http.get('/archive/fill/docs', { params }),
  fillTpl: (id) => http.get(`/archive/fill/tpls/${id}`),
  fillCreate: (body, cfg) => http.post('/archive/fill/tpls', body, cfg),
  fillSave: (id, body, cfg) => http.put(`/archive/fill/tpls/${id}`, body, cfg),
  fillConfirm: (id) => http.put(`/archive/fill/tpls/${id}/confirm`),
  fillOcr: (body, cfg) => http.post('/archive/fill/ocr', body, cfg),
  fillIngest: (file, docId) => {
    const data = new FormData()
    data.append('file', file)
    return http.post('/archive/fill/ingest', data, { timeout: 120000, params: { docId } })
  },
  matchBoard: () => http.get('/archive/match'),
  matchResolve: (params) => http.get('/archive/match/resolve', { params }),
  matchPacks: (kw) => http.get('/archive/match/packs', { params: { kw } }),
  matchSave: (body) => http.put('/archive/match/rules', body),
  matchAdd: (body) => http.post('/archive/match/rules', body),
  matchUpdate: (id, body) => http.put(`/archive/match/rules/${id}`, body),
  matchRemove: (id) => http.delete(`/archive/match/rules/${id}`)
}
