import OrderList from './OrderList.vue'
import OrderDetail from './OrderDetail.vue'
import CustomerArchive from './CustomerArchive.vue'
import './order.css'

export const orderRoutes = [
  { path: 'orders', name: 'orders', component: OrderList },
  { path: 'orders/:id', name: 'order-detail', component: OrderDetail },
  { path: 'customers', name: 'customers', component: CustomerArchive }
]
