<template>
  <div>
    <div
      v-for="node in nodes"
      :key="node.code"
    >
      <div class="ar-tn" :class="{ on: on === node.code }" @click="$emit('pick', node.code)">
        {{ node.name }} <span class="c">{{ node.qty }}</span>
      </div>
      <div v-if="node.children?.length" class="ar-lv2">
        <TreeNodes :nodes="node.children" :on="on" @pick="(code) => $emit('pick', code)" />
      </div>
    </div>
  </div>
</template>

<script setup>
defineProps({
  nodes: { type: Array, default: () => [] },
  on: { type: String, default: '' }
})
defineEmits(['pick'])
</script>
