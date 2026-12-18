import ArchiveLibrary from './ArchiveLibrary.vue'
import PrintBatch from './PrintBatch.vue'
import PermissionGrade from './PermissionGrade.vue'
import DrawFill from './DrawFill.vue'
import DrawMatch from './DrawMatch.vue'
import './archive.css'

export const archiveRoutes = [
  { path: 'archive', name: 'archive', component: ArchiveLibrary },
  { path: 'draw-fill', name: 'draw-fill', component: DrawFill },
  { path: 'draw-match', name: 'draw-match', component: DrawMatch },
  { path: 'print', name: 'print', component: PrintBatch },
  { path: 'permission', name: 'permission', component: PermissionGrade }
]
