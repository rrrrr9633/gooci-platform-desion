import http from '../../api/http'

export const orderApi = {
  board: (params) => http.get('/order/orders', { params }),
  one: (id) => http.get(`/order/orders/${id}`),
  create: (body) => http.post('/order/orders', body),
  update: (id, body) => http.put(`/order/orders/${id}`, body),
  parse: (rawText) => http.post('/order/orders/parse', { rawText }),
  addLine: (id, body) => http.post(`/order/orders/${id}/lines`, body),
  removeLine: (id, lineId) => http.delete(`/order/orders/${id}/lines/${lineId}`),
  pay: (id, payStatus) => http.put(`/order/orders/${id}/pay`, { payStatus }),
  issue: (id) => http.put(`/order/orders/${id}/issue`),
  close: (id) => http.put(`/order/orders/${id}/close`),
  customers: () => http.get('/order/customers'),
  tree: () => http.get('/order/customers/tree'),
  byCustomer: (code) => http.get(`/order/customers/${code}/orders`)
}
