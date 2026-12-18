import DeliveryNote from './DeliveryNote.vue'
import ReportCenter from './ReportCenter.vue'
import DeliveryBoard from './DeliveryBoard.vue'
import DueBoard from './DueBoard.vue'
import DeliveryRecords from './DeliveryRecords.vue'
import './ship.css'

export const shipRoutes = [
  { path: 'delivery', name: 'delivery', component: DeliveryNote },
  { path: 'report', name: 'report', component: ReportCenter },
  { path: 'delivery-board', name: 'delivery-board', component: DeliveryBoard },
  { path: 'due-board', name: 'due-board', component: DueBoard },
  { path: 'delivery-records', name: 'delivery-records', component: DeliveryRecords }
]
