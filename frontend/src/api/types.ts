/**
 * 后端返回的数据形状。**这里是唯一一份定义**，页面不许自己再写一遍 interface。
 *
 * 字段跟后端 DTO 一一对应（见 docs/API.md）。后端加字段不会让前端崩，
 * 但前端要是把名字写错，tsserver 会当场报错——这就是单独放一个文件的理由。
 */

/**
 * 错误返回体：RFC 9457（problem+json，D32）。后端所有失败都长这样，且**故意不带 `type` 网址**。
 *
 * 用法纪律：**只准用 `code` 做分支**；`detail` 是给用户看的句子；`title` 是 HTTP 状态短语
 * （"Conflict"这种英文），不要显示、更不要拿它判断；`raw` 放"查看原始日志"的折叠区，可能没有这个键。
 */
export interface ProblemDetail {
  /** HTTP 状态短语，如 "Conflict"。不是业务标题，别用。 */
  title?: string
  /** HTTP 状态码，与响应本身的 status 重复 */
  status?: number
  /** 这一次具体怎么回事，中文人话，可直接显示 */
  detail?: string
  /** 机器码：ACCOUNT_BUSY / SPEED_LOCKED_BY_CONCURRENCY / ... —— 唯一的分支依据 */
  code?: string
  /** 上游原文或额外线索；没有额外线索时后端不返回这个键 */
  raw?: string
}

export interface ProblemDetail {
  /** HTTP 状态短语，如 "Conflict"。不是业务标题，别用。 */
  title?: string
  /** HTTP 状态码，与响应本身的 status 重复 */
  status?: number
  /** 这一次具体怎么回事，中文人话，可直接显示 */
  detail?: string
  /** 机器码：ACCOUNT_BUSY / SPEED_LOCKED_BY_CONCURRENCY / ... —— 唯一的分支依据 */
  code?: string
  /** 上游原文或额外线索；没有额外线索时后端不返回这个键 */
  raw?: string
}

/** 账号。数据来自 `GET /api/accounts`，永远不含密码字段（库里是明文，但接口不带）。 */
export interface Account {
  /** 账号 id。删/停用/点「测试登录」都靠它定位。 */
  id: number
  /** 用户自己起的名字（"主账号"），只用于显示，和登录名无关。 */
  name: string
  /** 学习通登录名，通常是手机号。**显示时要打码**（只留前 3 后 4）。 */
  username: string
  /** 是否启用。停用后不能建新任务，已在跑的任务不受影响。 */
  enabled: boolean
  /** 添加时间，ISO-8601 UTC 字符串，可直接 new Date() 解析。 */
  createdAt: string
  /** 最近一次真正起任务的时间；从没跑过是 null。 */
  lastUsedAt: string | null
}

/**
 * 「测试登录」的结论（`POST /api/accounts/{id}/login-check`）。
 * 这个接口永远 200，密码不对也算它回答了问题——不走 problem+json。
 */
export interface VerifyOutcome {
  /** 能不能继续下一步（保存账号）。false = 试过了、没通过。 */
  ok: boolean
  /** 这次到底有没有**真的去试过**登录。false = 压根没试（现在就是这个状态），
   *  此时 ok=true 只代表「没发现问题」，不代表「密码对」。 */
  verified: boolean
  /** 分支码：OK / VERIFY_SKIPPED / LOGIN_FAILED … */
  code: string
  /** 中文人话，可直接显示。 */
  message: string
  /** 上游原文，放「查看原始日志」折叠区；没有时是空串。 */
  raw: string
}

/** A course available to a stored account. */
export interface Course {
  courseId: string
  clazzId: string
  cpi: string
  title: string
  teacher: string
}

/** 建任务的请求体。**一个账号一条任务**：传 3 个账号会建 3 条任务。 */
export interface CreateJobRequest {
  /** 要跑哪些账号（账号 id）。任何一个账号已有任务在跑都会整体拒绝（409 ACCOUNT_BUSY）。 */
  accountIds: number[]
  /** 课程 id。上游用字符串 id，不是数字。目前只能手填（自动拉课程列表要登录上游）。 */
  courseList: string[]
  /** 同一账号内同时跑几个章节（1–8，对应上游 ini 的 `jobs` 键，**不是**跑几个任务）。不传用设置页默认值。 */
  chapterJobs?: number
  /** 播放倍速，(0, 2]。约束：chapterJobs > 6 时不能是 2（D19）。 */
  speed?: number
  /** 章节没开放时怎么办：retry=重试（默认）/ continue=跳过。 */
  notopenAction?: 'retry' | 'continue'
  taskType?: 'COURSE' | 'HOMEWORK'
  homeworkLinks?: string[]
  /** 自动作业模式的种子作业链接（首次没有 enc 缓存时用来取 enc）。 */
  homeworkSeed?: string
  submitHomework?: boolean
}

/** 任务状态。前两个不是终态，后三个是。 */
export type JobStatus = 'QUEUED' | 'RUNNING' | 'SUCCESS' | 'FAILED' | 'CANCELLED'

/** 任务。列表、详情、取消接口都返回这个形状。 */
export interface Job {
  /** 任务 id（j_ 开头）。详情页、取消、SSE 订阅都用它。 */
  id: string
  /** 属于哪个账号。账号被删后这个 id 查不到账号，但历史任务里还留着。 */
  accountId: number
  /** 账号名。**可能为 null**（账号被删过）→ 显示"已删除的账号"。 */
  accountName: string | null
  /** 见 JobStatus。 */
  status: JobStatus
  /** 这次要刷的课程 id。 */
  courseList: string[]
  /** **当前任务点**百分比 0–100，不是整个任务的完成度（一门课有几十个任务点）。 */
  progress: number
  /** 当前任务点名字，例如"章节3视频"；还没出过进度是 null。 */
  currentTask: string | null
  /** 失败原因。成功是 null；失败时通常含 Python 的 stderr 末段。 */
  error: string | null
  /** 建任务时间（ISO-8601 UTC 字符串，下同）。 */
  createdAt: string | null
  /** 真正起进程的时间；还在排队是 null。 */
  startedAt: string | null
  /** 结束时间（成功/失败/取消都算）；没结束是 null。 */
  finishedAt: string | null
  /** Python 进程退出码。从未起来过是 null；0 = 上游认为成功。 */
  exitCode: number | null
  /** 建任务时选择的章节并发数。 */
  chapterJobs: number
}

/** 总览页一次拿全（`GET /api/overview`）。四个数字由后端算好，前端不要再 filter 列表。 */
export interface Overview {
  /** 现在真正在跑的任务数（只算 RUNNING，不含排队）。 */
  runningCount: number
  /** 今天成功收场的任务数。"今天"按后端机器时区的自然日算。 */
  successToday: number
  /** 今天失败的任务数（取消也算在这一栏）。 */
  failedToday: number
  /** 本地保存的账号总数。 */
  accountCount: number
  /** 正在跑的清单（最多 20 条）。空的时候是空数组，不是 null。 */
  running: {
    /** 任务 id，点卡片跳详情。 */
    id: string
    /** 账号名；null = 账号已被删除。 */
    accountName: string
    /** 当前任务点百分比 0–100。 */
    progress: number
    /** 当前任务点名；刚启动还没出进度时 null。 */
    currentTask: string | null
    /** 开始时间，前端用它算"跑了多久"。 */
    startedAt: string | null
  }[]
  /** 最近结束的清单（最多 10 条），按结束时间倒序。 */
  recent: {
    /** 任务 id。 */
    id: string
    /** 账号名；null = 账号已被删除。 */
    accountName: string
    /** 当时带了几门课（不是完成了几门）。 */
    courseCount: number
    /** SUCCESS / FAILED / CANCELLED。 */
    status: JobStatus
    /** 结束时间。 */
    finishedAt: string | null
  }[]
}

/** 设置（`GET/PUT /api/settings`）。 */
export interface SettingsResponse {
  /** 键 → 值的字符串表。键名固定，见 docs/API.md §5；值全是字符串（数字也要转成字符串）。 */
  values: Record<string, string>
  /** 数据目录，**只读**：它由后端启动参数决定，改它必须重启进程。 */
  dataDir: string
  /** 后端给出的"什么时候生效"说明，键是设置项名。直接显示，不要在前端另编一套。 */
  notes: Record<string, string>
}

/** 「浏览…」按钮的结果（`POST /api/system/pick-directory`）。 */
export interface DirectoryPick {
  /** 选中的绝对路径；用户取消或没选时是 null。 */
  path: string | null
  /** 用户点了取消（**不是错误**，别弹红色提示）。 */
  cancelled: boolean
  /** 给用户看的一句话（"没有选择目录"/"选择完成"）。 */
  message: string
}

/**
 * worker 写进 events.jsonl 的一行，经 SSE 原样推给浏览器。
 * `type` 决定其它字段有哪些，所以下面的字段都是"看情况存在"。
 */
export interface JobEvent {
  /** worker 自己递增的序号；**后端补发的终态事件固定是 0**，按 seq 去重时要跳过 0。 */
  seq: number
  /** epoch 秒（浮点），日志行按它显示时间。 */
  ts: number
  /** 哪个任务。 */
  jobId: string
  /** 事件类型，决定下面哪些字段有意义。 */
  type: 'job.started' | 'log' | 'task.progress' | 'heartbeat' | 'job.finished' | 'job.failed' | string
  /** 仅 `log`：上游日志级别（INFO/WARNING/ERROR/DEBUG）。 */
  level?: string
  /** 仅 `log`：日志正文。 */
  msg?: string
  /** 仅 `task.progress`：任务点名字，例如"章节3视频"。 */
  name?: string
  /** 仅 `task.progress`：该任务点百分比 0–100。 */
  percent?: number
  /** 仅 `task.progress`：已播时长，如 "01:20"。 */
  position?: string
  /** 仅 `task.progress`：总时长，如 "03:10"。 */
  total?: string
  /** 仅终态事件：success / cancelled 等。 */
  status?: string
  /** 仅 `job.failed`：失败原因。 */
  error?: string | null
  /** 仅 `job.failed`：进程退出码。 */
  exitCode?: number
  /** true = 这条是后端补的（进程崩了没留结论，或用户取消），不是 worker 产生的。 */
  synthetic?: boolean
  /** 仅 `job.finished`：这次跑了多少秒。 */
  elapsedSeconds?: number
}
