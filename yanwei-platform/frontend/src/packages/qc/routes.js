import QcList from './QcList.vue'
import QcFill from './QcFill.vue'
import StdPage from './StdPage.vue'
import TplPage from './TplPage.vue'
import './qc.css'

export const qcRoutes = [
  { path: 'inspection', name: 'inspection', component: QcList },
  { path: 'inspection/:id', name: 'qc-fill', component: QcFill },
  { path: 'standard', name: 'standard', component: StdPage },
  { path: 'template', name: 'template', component: TplPage }
]
