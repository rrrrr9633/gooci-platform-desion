const nativeDescriptions = {
  ask_user_question: '向用户提出问题，收集完成任务所需的信息或选择。',
  bash: '执行 Bash 命令，处理文件、运行程序和完成终端任务。',
  pwsh: '执行 PowerShell 命令，处理文件和运行程序。',
  create_goal: '创建任务目标，跟踪后续执行进度。',
  edit: '修改文件中的指定内容。',
  exit_plan_mode: '提交执行计划，请求结束规划阶段。',
  get_goal: '查看当前任务目标、状态和执行进度。',
  glob: '按文件名或路径模式查找文件。',
  grep: '搜索文件内容，定位匹配的文本。',
  interrupt_agent: '中断正在执行的子代理任务。',
  job_kill: '停止指定的后台任务。',
  job_list: '列出后台任务及其运行状态。',
  job_output: '读取后台任务的输出结果。',
  list_agents: '查看子代理列表及其执行状态。',
  present: '向用户展示生成的文件或任务成果。',
  read: '读取文件内容。',
  read_image: '读取图片，供模型分析图像内容。',
  schedule_create: '创建定时任务或周期性任务。',
  schedule_delete: '删除已有的定时任务。',
  schedule_list: '查看已配置的定时任务。',
  schedule_update: '修改定时任务的配置。',
  send_message: '向协作中的其他代理发送消息。',
  skill: '读取技能说明，按对应流程完成任务。',
  subagent: '启动子代理，委派独立任务。',
  subagent_fork: '继承当前上下文，启动子代理处理任务。',
  todo_write: '创建和更新任务清单。',
  update_goal: '更新当前任务目标的状态。',
  web_fetch: '获取指定网页的内容。',
  web_search: '搜索互联网信息。',
  workflow: '编排并执行多步骤工作流。',
  working_directory: '查看或设置任务的工作目录。',
  write: '创建文件或写入文件内容。',
  run_code: '通过代码编排和调用工具。',
  write_stdin: '向运行中的终端进程发送输入或读取新输出。',
}

/** Descriptive metadata does not change resource identities or frozen manifests. */
export function migrateResourceDescriptions(db) {
  db.exec(`
    ALTER TABLE resources ADD COLUMN description TEXT NOT NULL DEFAULT '';
    ALTER TABLE resources ADD COLUMN description_manual INTEGER NOT NULL DEFAULT 0;
  `)
  const update = db.prepare('UPDATE resources SET description=? WHERE id=? AND kind=?')
  for (const [name, description] of Object.entries(nativeDescriptions)) update.run(description, 'tool:' + name, 'tool')
  update.run('提供基础对话与终端命令能力，适合轻量任务。', 'preset:minimal', 'preset')
  update.run('提供文件读写、搜索、任务规划与协作等通用能力。', 'preset:standard', 'preset')
  db.exec('PRAGMA user_version = 7')
}
