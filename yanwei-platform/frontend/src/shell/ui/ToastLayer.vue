<template>
  <div class="toast-layer">
    <div v-for="item in notice.toasts" :key="item.id" class="toast" :class="item.kind">
      {{ item.text }}
    </div>
  </div>
</template>

<script setup>
import { notice } from './notice'
</script>
