<template>
  <svg class="nav-ico" viewBox="0 0 24 24" aria-hidden="true">
    <path :d="d" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" />
  </svg>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({ code: { type: String, default: '' } })

const MAP = {
  archive: 'M4 7.5h16M4 12h16M4 16.5h10',
  'draw-fill': 'M5 19h14M7 15.5L16.5 6a1.5 1.5 0 0 1 2.1 2.1L9.1 17.6 5 19l1.4-4.1z',
  'draw-match': 'M8 8a3 3 0 1 0-3 3h3M16 16a3 3 0 1 0 3-3h-3M9 9l6 6',
  print: 'M7 8V5h10v3M7 16H5a1 1 0 0 1-1-1v-5h16v5a1 1 0 0 1-1 1h-2M8 13h8v6H8z',
  permission: 'M8 11V8a4 4 0 0 1 8 0v3M7 11h10v9H7z',
  orders: 'M7 4h10v16H7zM10 8h4M10 12h4M10 16h3',
  customers: 'M9 10a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM4 19a5 5 0 0 1 10 0M17 11a2.2 2.2 0 1 0 0-4.4M16 19a4 4 0 0 1 4-3.2',
  inspection: 'M9 4h6l1 3h3v13H5V7h3zM9 13h6M9 16h4',
  delivery: 'M3 16V8h11v8H3zM14 11h5l2 3v2h-7M6.5 18.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM17.5 18.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3z',
  report: 'M7 4h8l4 4v12H7zM15 4v4h4M10 13h6M10 16h4',
  'delivery-board': 'M4 19V5h5v14H4zM10 19V9h5v10h-5zM16 19v-7h4v7h-4z',
  'due-board': 'M7 4v2M17 4v2M5 8h14M6 6h12v14H6zM9 12h2M13 12h2M9 16h2',
  'delivery-records': 'M5 7h14v12H5zM9 4h6v3H9z',
  standard: 'M4 20L12 4l8 16M8.2 14h7.6',
  template: 'M5 5h14v14H5zM9 5v14M5 10h4',
  actors: 'M9 10a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM4 19a5 5 0 0 1 10 0M16 8h4M18 6v4'
}

const d = computed(() => MAP[props.code] || 'M5 12h14')
</script>
