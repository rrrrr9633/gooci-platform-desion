<template>
  <section class="ops-page">
    <h2>{{ title }}</h2>
    <el-table :key="title" :data="[]" :empty-text="`${title}暂未接入`" class="ops-panel">
      <el-table-column v-for="label in columns" :key="label" :label="label" min-width="106" />
    </el-table>
  </section>
</template>

<script setup>
defineProps({ title: String, columns: Array })
</script>
