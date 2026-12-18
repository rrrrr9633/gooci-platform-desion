import http from '../../api/http'

export const qcApi = {
  board: (params) => http.get('/qc/tasks', { params }),
  one: (id) => http.get(`/qc/tasks/${id}`),
  create: (body) => http.post('/qc/tasks', body),
  save: (id, body) => http.put(`/qc/tasks/${id}`, body),
  generate: (id, body) => http.post(`/qc/tasks/${id}/generate`, body || { scope: 'all' }),
  submit: (id) => http.put(`/qc/tasks/${id}/submit`),
  approve: (id) => http.put(`/qc/tasks/${id}/approve`),
  reject: (id) => http.put(`/qc/tasks/${id}/reject`),
  voidTask: (id) => http.put(`/qc/tasks/${id}/void`),
  std: (params) => http.get('/qc/std', { params }),
  addGrade: (body) => http.post('/qc/std/grades', body),
  saveStd: (body) => http.put('/qc/std', body),
  publishStd: (body) => http.post('/qc/std/publish', body),
  tpls: () => http.get('/qc/tpls'),
  tpl: (id) => http.get(`/qc/tpls/${id}`),
  createTpl: (body) => http.post('/qc/tpls', body || {}),
  saveTpl: (id, body) => http.put(`/qc/tpls/${id}`, body),
  copyTpl: (id) => http.post(`/qc/tpls/${id}/copy`),
  defaultTpl: (id) => http.put(`/qc/tpls/${id}/default`),
  publishTpl: (id) => http.put(`/qc/tpls/${id}/publish`),
  removeTpl: (id) => http.delete(`/qc/tpls/${id}`)
}
