import { spawn } from 'node:child_process'
import { fileURLToPath } from 'node:url'

if (process.platform !== 'linux') {
  console.error('此验证必须在 Linux 上运行，不能用跳过的测试替代 Linux 沙箱验证。')
  process.exitCode = 1
} else {
  const env = { ...process.env }
  delete env.GOOCI_TEST_SANDBOX_BLOCKED
  const child = spawn(process.execPath, ['--test', '--test-concurrency=1', 'tests/personal-subprocess.test.mjs', 'tests/linux-sandbox.test.mjs'], {
    cwd: fileURLToPath(new URL('../', import.meta.url)), env, stdio: 'inherit',
  })
  child.once('error', error => { console.error(error.message); process.exitCode = 1 })
  child.once('exit', code => { process.exitCode = code ?? 1 })
}
