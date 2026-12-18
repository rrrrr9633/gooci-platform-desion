<template>
  <section class="page">
    <h1>{{ title }}</h1>
  </section>
</template>

<script setup>
import { computed, inject } from 'vue'
import { useRoute } from 'vue-router'
import { FALLBACK_NAV } from '../data/navFallback'

const route = useRoute()
const tree = inject('navTree')

const title = computed(() => {
  const code = String(route.params.code || '')
  const groups = tree?.value?.groups || FALLBACK_NAV.groups
  for (const group of groups) {
    const hit = (group.items || []).find((item) => item.code === code)
    if (hit) return hit.name
  }
  return ''
})
</script>
