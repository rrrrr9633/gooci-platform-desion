import http from '../../api/http'

export const shipApi = {
  draft: () => http.get('/ship/draft'),
  save: (body) => http.put('/ship/draft', body),
  addLines: (ids) => http.post('/ship/draft/lines', { ids }),
  removeLine: (id) => http.delete(`/ship/draft/lines/${id}`),
  pickLines: (params) => http.get('/ship/pick-lines', { params }),
  fit: () => http.post('/ship/draft/fit'),
  genDraftReports: () => http.post('/ship/draft/reports'),
  confirm: () => http.put('/ship/draft/confirm'),
  reports: (params) => http.get('/ship/reports', { params }),
  report: (id) => http.get(`/ship/reports/${id}`),
  generate: (ids) => http.post('/ship/reports/generate', { ids: ids || [] }),
  reprint: (id) => http.put(`/ship/reports/${id}/reprint`),
  records: (params) => http.get('/ship/records', { params }),
  board: (params) => http.get('/ship/board', { params }),
  due: (params) => http.get('/ship/due', { params }),
  delay: (lineId, body) => http.put(`/ship/due/${lineId}`, body)
}
