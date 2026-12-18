import { createRouter, createWebHistory } from 'vue-router'
import ShellLayout from '../layouts/ShellLayout.vue'
import BlankPage from '../views/BlankPage.vue'
import ActorPage from '../shell/ActorPage.vue'
import { archiveRoutes } from '../packages/archive/routes'
import { orderRoutes } from '../packages/order/routes'
import { qcRoutes } from '../packages/qc/routes'
import { shipRoutes } from '../packages/ship/routes'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      component: ShellLayout,
      children: [
        { path: '', name: 'home', component: BlankPage },
        ...archiveRoutes,
        ...orderRoutes,
        ...qcRoutes,
        ...shipRoutes,
        { path: 'actors', name: 'actors', component: ActorPage },
        { path: ':code', name: 'module', component: BlankPage }
      ]
    }
  ]
})

export default router
