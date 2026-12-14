#!/usr/bin/env node
/**
 * 后端接口冒烟测试（M2 的回归脚本，不需要真账号、不需要联网）。
 *
 * 跑法：
 *   1. 起一个假上游模式的后端（另开一个窗口）：
 *      cd backend
 *      $env:FAKE_MODE='normal'
 *      java -jar target\superstar-api-0.0.1-SNAPSHOT.jar --server.port=18080 ^
 *        --superstar.data-dir=..\.tmp\smoke --superstar.worker-script=..\service\worker.py ^
 *        --superstar.upstream-dir=..\service\tests\fake_upstream
 *   2. node scripts\api-smoke.mjs http://127.0.0.1:18080
 *
 * 它检查的是"接口之间的约定"，不是上游刷课本身：
 * 账号增删改查、D19 并发规则的**服务端**校验、建任务、SSE 实时事件、任务落库、总览、设置。
 * 加 --cancel 还会额外验证"取消能把进程干净杀掉"（那需要后端跑在 FAKE_MODE=hang 下）。
 */
import { readFile } from 'node:fs/promises'

const base = (process.argv[2] ?? 'http://127.0.0.1:18080').replace(/\/$/, '')
const withCancel = process.argv.includes('--cancel')
const withConcurrency = process.argv.includes('--concurrency')
const results = []

function check(name, ok, detail = '') {
  results.push({ name, ok })
  console.log((ok ? '[PASS] ' : '[FAIL] ') + name + (detail ? ' — ' + detail : ''))
}

async function call(method, path, body) {
  const res = await fetch(base + path, {
    method,
    headers: body ? { 'content-type': 'application/json' } : undefined,
    body: body ? JSON.stringify(body) : undefined,
  })
  const text = await res.text()
  let json = null
  try { json = text ? JSON.parse(text) : null } catch { json = text }
  return { status: res.status, json }
}

const randomPhone = () => '138' + String(Math.floor(Math.random() * 1e8)).padStart(8, '0')

async function main() {
  const health = await call('GET', '/api/health')
  check('GET /api/health 返回 ok', health.status === 200 && health.json?.status === 'ok', JSON.stringify(health.json))

  const meta = await call('GET', '/api/meta')
  check('GET /api/meta 带出 dataDir 与 authRequired', meta.status === 200 && typeof meta.json?.dataDir === 'string')
  check('PC 端默认为无口令（D18）', meta.json?.authRequired === false)

  // 账号：加账号不校验密码（D27），所以试探端点必须已经不在了
  const verifyGone = await call('POST', '/api/accounts/verify', { username: randomPhone(), password: 'x'.repeat(8) })
  check('POST /api/accounts/verify 已移除（D31）', verifyGone.status === 404 || verifyGone.status === 405, '实际 ' + verifyGone.status)

  const phone = randomPhone()
  const created = await call('POST', '/api/accounts', { name: '冒烟账号', username: phone, password: 'smoke-pass' })
  check('POST /api/accounts 建账号', created.status === 201 && typeof created.json?.id === 'number')
  check('账号返回体里没有密码字段', !JSON.stringify(created.json).includes('password'))
  const accountId = created.json?.id

  const smokeConfig = {
    tiku: JSON.stringify({ provider: 'SmokeOnly', go_authorization: 'smoke-token' }),
    notification: JSON.stringify({ provider: 'SmokeOnly', url: 'https://example.invalid/smoke' }),
  }
  const configured = await call('PUT', '/api/settings', smokeConfig)
  check('题库与通知冒烟配置可保存', configured.status === 200
    && configured.json?.values?.tiku === smokeConfig.tiku
    && configured.json?.values?.notification === smokeConfig.notification)

  const dupRaw = await fetch(base + '/api/accounts', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ name: '重复', username: phone, password: 'x' }),
  })
  const dupType = dupRaw.headers.get('content-type') ?? ''
  const dupBody = await dupRaw.json()
  check('错误体是 RFC 9457 problem+json', dupType.includes('application/problem+json'), dupType)
  const problemType = String(dupBody.type ?? 'about:blank')
  check('problem 带机器码 code / 人话 detail / 状态短语 title',
    typeof dupBody.code === 'string' && typeof dupBody.detail === 'string' && typeof dupBody.title === 'string',
    JSON.stringify({ code: dupBody.code, title: dupBody.title }))
  check('type 是标准哨兵 about:blank，不是自建错误码网址',
    problemType === 'about:blank', problemType)

  const dup = await call('POST', '/api/accounts', { name: '重复', username: phone, password: 'x' })
  check('同账号名再加一次 -> 409 ACCOUNT_DUPLICATE', dup.status === 409 && dup.json?.code === 'ACCOUNT_DUPLICATE')

  const list = await call('GET', '/api/accounts')
  check('GET /api/accounts 能查到刚加的账号', list.status === 200 && list.json.some(a => a.id === accountId))

  // D19：服务端才是防线
  const badSpeed = await call('POST', '/api/jobs', { accountIds: [accountId], courseList: ['268741619'], chapterJobs: 8, speed: 2.0 })
  check('8 并发 + 2 倍速被服务端拒绝', badSpeed.status === 400 && badSpeed.json?.code === 'SPEED_LOCKED_BY_CONCURRENCY')
  const badJobs = await call('POST', '/api/jobs', { accountIds: [accountId], courseList: ['268741619'], chapterJobs: 99, speed: 1.5 })
  check('章节并发超出 1-8 被拒绝', badJobs.status === 400 && badJobs.json?.code === 'CHAPTER_JOBS_OUT_OF_RANGE')

  // 建任务 + 订阅事件流
  const job = await call('POST', '/api/jobs', { accountIds: [accountId], courseList: ['268741619'], chapterJobs: 4, speed: 1.5 })
  check('POST /api/jobs 建任务', job.status === 201 && job.json?.[0]?.status === 'QUEUED', JSON.stringify(job.json?.[0]?.id))
  const jobId = job.json?.[0]?.id

  const busy = await call('POST', '/api/jobs', { accountIds: [accountId], courseList: ['246831735'], chapterJobs: 4, speed: 1.5 })
  check('同一账号再建任务 -> 409 ACCOUNT_BUSY', busy.status === 409 && busy.json?.code === 'ACCOUNT_BUSY')

  const headersAt = Date.now()
  const sse = await fetch(base + '/api/jobs/' + jobId + '/events')
  check('SSE 立刻回响应头（不等到第一条业务事件）', sse.headers.get('content-type')?.includes('text/event-stream') === true, (Date.now() - headersAt) + 'ms')

  const reader = sse.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  const events = []
  const deadline = Date.now() + 30000
  while (Date.now() < deadline) {
    const race = await Promise.race([
      reader.read(),
      new Promise(resolve => setTimeout(() => resolve({ done: true, timeout: true }), Math.max(0, deadline - Date.now()))),
    ])
    if (race.timeout) break
    if (race.done) break
    buffer += decoder.decode(race.value, { stream: true })
    const parts = buffer.split('\n\n')
    buffer = parts.pop() ?? ''
    for (const part of parts) {
      const line = part.split('\n').find(l => l.startsWith('data:'))
      if (line) events.push(JSON.parse(line.slice(5).trim()))
    }
    if (events.some(e => e.type === 'job.finished' || e.type === 'job.failed')) break
  }
  await reader.cancel().catch(() => {})

  const kinds = new Set(events.map(e => e.type))
  check('事件流里有 job.started', kinds.has('job.started'))
  check('事件流里有 task.progress（进度正则生效）', kinds.has('task.progress'), events.filter(e => e.type === 'task.progress').length + ' 条')
  check('事件流里有终态 job.finished', kinds.has('job.finished'))

  await new Promise(resolve => setTimeout(resolve, 600))
  const detail = await call('GET', '/api/jobs/' + jobId)
  check('任务落库为 SUCCESS 且进度 100', detail.json?.status === 'SUCCESS' && detail.json?.progress === 100,
    'status=' + detail.json?.status + ' progress=' + detail.json?.progress)

  const configPath = `${meta.json.dataDir}/jobs/${jobId}/config.ini`
  const renderedConfig = await readFile(configPath, 'utf8')
  check('题库与通知配置进入任务 INI', renderedConfig.includes('go_authorization=smoke-token')
    && renderedConfig.includes('url=https://example.invalid/smoke'))

  const overview = await call('GET', '/api/overview')
  check('GET /api/overview 有今日统计', overview.status === 200 && overview.json?.successToday >= 1)

  const settings = await call('GET', '/api/settings')
  check('GET /api/settings 带默认值', settings.status === 200 && settings.json?.values?.defaultChapterJobs === '4')
  const put = await call('PUT', '/api/settings', { defaultChapterJobs: '3' })
  check('PUT /api/settings 能改且回显', put.status === 200 && put.json?.values?.defaultChapterJobs === '3')
  const accountConcurrency = await call('PUT', '/api/settings', { perAccountConcurrency: '2' })
  check('当前不支持同账号多任务时拒绝单账号并发 2', accountConcurrency.status === 400)
  const putBad = await call('PUT', '/api/settings', { notAKey: '1' })
  check('PUT 未知设置项 -> 400', putBad.status === 400)

  if (withCancel) {
    const slow = await call('POST', '/api/jobs', { accountIds: [accountId], courseList: ['268741619'], chapterJobs: 4, speed: 1.5 })
    const slowId = slow.json?.[0]?.id
    await new Promise(resolve => setTimeout(resolve, 2500))
    const cancelled = await call('POST', '/api/jobs/' + slowId + '/cancel')
    check('取消 -> CANCELLED', cancelled.status === 200 && cancelled.json?.status === 'CANCELLED')
    const again = await call('POST', '/api/jobs/' + slowId + '/cancel')
    check('重复取消 -> 409', again.status === 409)
  }

  if (withConcurrency) {
    const savedSettings = await call('GET', '/api/settings')
    const originalLimit = savedSettings.json?.values?.globalConcurrency ?? '4'
    const accountIds = []
    for (let index = 0; index < 4; index++) {
      const account = await call('POST', '/api/accounts', {
        name: '并发验证账号 ' + index,
        username: randomPhone(),
        password: 'smoke-pass',
      })
      if (account.status === 201) accountIds.push(account.json.id)
    }

    const setTwo = await call('PUT', '/api/settings', { globalConcurrency: '2' })
    const batch = await call('POST', '/api/jobs', {
      accountIds,
      courseList: ['999999999'],
      chapterJobs: 1,
      speed: 1,
    })
    const batchJobs = Array.isArray(batch.json) ? batch.json : []
    const batchIds = batchJobs.map(item => item.id)
    async function waitForRunning(count) {
      const deadline = Date.now() + 15000
      let statuses = []
      while (Date.now() < deadline) {
        const jobs = await Promise.all(batchIds.map(id => call('GET', '/api/jobs/' + id)))
        statuses = jobs.map(item => item.json?.status)
        if (statuses.filter(status => status === 'RUNNING').length >= count) return statuses
        await new Promise(resolve => setTimeout(resolve, 150))
      }
      return statuses
    }

    const atTwo = await waitForRunning(2)
    check('全局并发设为 2 时最多启动 2 个任务',
      setTwo.status === 200 && batch.status === 201 && atTwo.filter(status => status === 'RUNNING').length === 2,
      JSON.stringify(atTwo))

    const setThree = await call('PUT', '/api/settings', { globalConcurrency: '3' })
    const atThree = await waitForRunning(3)
    check('运行中扩容到 3 后队列启动第 3 个任务',
      setThree.status === 200 && atThree.filter(status => status === 'RUNNING').length === 3,
      JSON.stringify(atThree))

    const shrink = await call('PUT', '/api/settings', { globalConcurrency: '1' })
    check('运行中缩容不会中断已启动的任务',
      shrink.status === 200 && atThree.filter(status => status === 'RUNNING').length === 3)

    await Promise.all(batchIds.map(id => call('POST', '/api/jobs/' + id + '/cancel')))
    const finalStatuses = await Promise.all(batchIds.map(async id => {
      for (let attempt = 0; attempt < 30; attempt++) {
        const detail = await call('GET', '/api/jobs/' + id)
        if (['CANCELLED', 'FAILED', 'SUCCESS'].includes(detail.json?.status)) return detail.json.status
        await new Promise(resolve => setTimeout(resolve, 100))
      }
      return 'TIMEOUT'
    }))
    check('并发验证任务均进入终态', finalStatuses.length === 4 && finalStatuses.every(status => status === 'CANCELLED'), JSON.stringify(finalStatuses))

    for (const id of accountIds) await call('DELETE', '/api/accounts/' + id)
    await call('PUT', '/api/settings', { globalConcurrency: originalLimit })
  }

  const remove = await call('DELETE', '/api/accounts/' + accountId)
  check('DELETE /api/accounts/{id} -> 204', remove.status === 204)
  const gone = await call('GET', '/api/jobs/' + jobId)
  check('删账号连带删掉它的任务记录', gone.status === 404)

  const failed = results.filter(r => !r.ok)
  console.log('\n' + (results.length - failed.length) + '/' + results.length + ' 通过')
  process.exit(failed.length === 0 ? 0 : 1)
}

main().catch(error => {
  console.error('冒烟脚本自己出错了：' + error.message)
  process.exit(2)
})
