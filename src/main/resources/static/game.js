import './landscape.js'
import { art } from './sprites.js'
import { pools, prizeImage, renderWheel, rotateTo } from './wheel.js'

const $ = selector => document.querySelector(selector)
const dialog = $('dialog')
const content = $('#content')
const delay = ms => new Promise(resolve => setTimeout(resolve,ms))
const userId = /^[a-z0-9_-]{1,64}$/
let user = localStorage.getItem('arcade.user') || 'alice'
if (!userId.test(user)) user = 'alice'
let pool = Number(localStorage.getItem('arcade.pool')) || 3
if (!pools[pool]) pool = 3
let balance = null
let busy = false
let toastTimer
let audio
let sound = localStorage.getItem('arcade.sound') === 'on'

function showSound() {
  const label = sound ? '关闭音效' : '开启音效'
  $('#sound').title = label
  $('#sound').setAttribute('aria-label',label)
  $('#sound').innerHTML = `<svg width="23" height="23" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.3" stroke-linejoin="round" stroke-linecap="round">
    <path d="M2 9h4l6-5v16l-6-5H2z"/><path d="${sound?'M16 8q4 4 0 8M19 4q8 8 0 16':'M16 9l6 6m0-6-6 6'}"/></svg>`
}
function play(...notes) {
  if (!sound || !window.AudioContext) return
  audio ??= new AudioContext()
  audio.resume()
  notes.forEach((frequency,i) => {
    const tone = audio.createOscillator()
    const gain = audio.createGain()
    const start = audio.currentTime + i*.105
    tone.type = 'square'
    tone.frequency.value = frequency
    tone.connect(gain).connect(audio.destination)
    gain.gain.setValueAtTime(.035,start)
    gain.gain.exponentialRampToValueAtTime(.001,start+.13)
    tone.start(start)
    tone.stop(start+.14)
  })
}
$('#sound').onclick = () => {
  sound = !sound
  localStorage.setItem('arcade.sound',sound?'on':'off')
  showSound()
  play(523,784)
}

function notify(message) {
  clearTimeout(toastTimer)
  $('#toast').textContent = message
  toastTimer = setTimeout(() => $('#toast').textContent = '',3200)
}
function open(title,html) {
  notify('')
  $('#dialog-title').textContent = title
  content.innerHTML = html
  dialog.showModal()
}
$('#close').onclick = () => dialog.close()
dialog.onclick = e => {
  if (e.target !== dialog) return
  const box = dialog.getBoundingClientRect()
  if (e.clientX<box.left || e.clientX>box.right || e.clientY<box.top || e.clientY>box.bottom) dialog.close()
}
const errors = {
  CLOSED:'活动暂未开放', ACTIVITY_NOT_FOUND:'活动不存在', BLOCKED:'当前用户无法参与活动',
  INSUFFICIENT_POINTS:'积分不足，兑换需要 10 积分', POINTS_REQUIRED:'未达到参与活动的积分要求',
  NO_TICKETS:'请先兑换抽奖次数', LIMIT_REACHED:'已达到本活动抽奖上限',
  RATE_LIMITED:'操作太频繁，请稍后重试', DEGRADED:'抽奖服务暂时不可用',
  BEHAVIOR_DISABLED:'签到暂未开放', BEHAVIOR_LIMIT:'已达到签到上限'
}
async function request(url,options={}) {
  const response = await fetch(url,{cache:'no-store',signal:AbortSignal.timeout(7000),...options})
  const data = await response.json()
  if (!response.ok) {
    const error = new Error(data.code)
    error.status = response.status
    throw error
  }
  return data
}
const player = () => '/users/'+user
const activity = () => '/activities/'+pool+player()
const pending = action => 'arcade.'+user+'.'+pool+'.'+action

// Keep the same key across timeouts and page reloads until the outcome is known.
async function submit(action) {
  const key = pending(action)
  const previous = sessionStorage.getItem(key)
  const operation = previous ? JSON.parse(previous) : {
    id: Array.from(crypto.getRandomValues(new Uint32Array(4)), n => n.toString(16).padStart(8,'0')).join(''),
    tickets: balance.tickets
  }
  sessionStorage.setItem(key,JSON.stringify(operation))
  try {
    const result = await request(activity()+'/'+action,{method:'POST',headers:{'Idempotency-Key':operation.id}})
    sessionStorage.removeItem(key)
    return {result, before:operation.tickets}
  } catch(error) {
    if (error.status < 500 && error.status !== 429) sessionStorage.removeItem(key)
    throw error
  }
}
function controls() {
  document.querySelectorAll('.pools button,#profile,#spin,#exchange,#refresh,#awards,#rules').forEach(btn => btn.disabled = busy)
  const checked = balance?.checkedIn
  $('#checkin').disabled = busy || checked
  $('#checkin').classList.toggle('done',!!checked)
  $('#checkin span').textContent = checked ? '今日已签到' : '每日签到'
  $('#checkin small').textContent = checked ? '明日再来' : '+20 积分'
  $('#exchange span').textContent = sessionStorage.getItem(pending('exchange')) ? '重试兑换' : '兑换次数'
  $('#spin span').textContent = sessionStorage.getItem(pending('draw')) ? '重试抽奖' : '点击抽奖'
}
async function run(task) {
  if (busy) return
  busy = true
  controls()
  try {
    await task()
  } catch(error) {
    notify(errors[error.message] || '暂时无法连接服务，请重试')
    if (error.status) await refresh().catch(() => {})
  } finally {
    busy = false
    controls()
  }
}
async function refresh() {
  const [wallet,state,checkin] = await Promise.all([
    request(player()+'/wallet'),request(activity()),request(player()+'/checkin')
  ])
  balance = {...wallet,...state,...checkin}
  $('#points').textContent = balance.points.toLocaleString()
  $('#tickets').textContent = balance.tickets.toLocaleString()
  controls()
}
async function loadPlayer() {
  balance = null
  $('#name').textContent = user
  $('#points').textContent = $('#tickets').textContent = '–'
  document.querySelectorAll('[data-pool]').forEach(btn =>
    btn.setAttribute('aria-pressed',Number(btn.dataset.pool) === pool))
  renderWheel(pool)
  await refresh()
}
async function waitForCredit(field,before) {
  for (const ms of [200,350,500,750,1000,1500]) {
    await delay(ms)
    await refresh()
    if (balance[field] > before) return true
  }
  return false
}
function checkin() {
  return run(async () => {
    await refresh()
    if (balance.checkedIn) return notify('今天已经签到过了')
    const before = balance.points
    await request(player()+'/checkin',{method:'POST'})
    notify('签到成功，积分发放中…')
    const issued = await waitForCredit('points',before)
    notify(issued ? '签到成功，20 积分已到账' : '签到已受理，请稍后刷新积分')
    play(659,988)
  })
}
function guide(message,label,action) {
  open('获取抽奖次数',`<div class="center">${prizeImage(302)}<p>${message}</p>
    <button class="action yellow">${label}</button></div>`)
  $('#content button').onclick = () => {
    dialog.close()
    action?.()
  }
}
function exchange() {
  return run(async () => {
    await refresh()
    if (!sessionStorage.getItem(pending('exchange')) && balance.points < 10) {
      if (!balance.checkedIn) return guide('积分不足，签到可领取 20 积分。','每日签到',checkin)
      return notify('积分不足 10 分，明天签到可再领积分')
    }
    const {before} = await submit('exchange')
    notify('兑换成功，抽奖次数发放中…')
    const issued = await waitForCredit('tickets',before)
    notify(issued ? '兑换成功，抽奖次数 +3' : '兑换已受理，如未到账请稍后刷新')
    play(523,659,784)
  })
}

const statusText = {PENDING:'发放中',ISSUED:'已发放',AWAITING_SHIPMENT:'待发货'}
function awardTitle(award) {
  return award.type === 'CREDIT' ? award.value+' 积分' : award.title
}
async function draw() {
  await refresh()
  if (!sessionStorage.getItem(pending('draw')) && !balance.tickets) {
    if (balance.points>=10 || sessionStorage.getItem(pending('exchange'))) {
      return guide('本奖池暂无抽奖次数，可用 10 积分兑换 3 次。','兑换次数',exchange)
    }
    if (!balance.checkedIn) return guide('先签到领 20 积分，再用 10 积分兑换 3 次抽奖机会。','每日签到',checkin)
    return guide('本奖池暂无抽奖次数，明天签到可再领积分。','知道了')
  }
  play(392,523,659,784)
  const {result} = await submit('draw')
  await rotateTo(pool,result.prize)
  play(523,659,784,1047)
  let award = result
  for (const ms of [0,350,650,1000]) {
    await delay(ms)
    try {
      award = await request(activity()+'/awards/'+result.orderId)
    } catch { break }
    if (award.status !== 'PENDING') break
  }
  open('抽奖结果',`<div class="center">${prizeImage(award.prize)}
    <h3></h3><p>${statusText[award.status] || '请到「我的奖品」查看发放状态'}</p>
    <button class="action yellow">返回转盘</button></div>`)
  $('#content h3').textContent = '恭喜获得 '+awardTitle(award)
  $('#content button').onclick = () => dialog.close()
  await refresh()
}
async function history() {
  const entries = await request(player()+'/awards')
  open('我的奖品',entries.length ? '<small>最近 50 条中奖记录，点击可查看订单号</small>' :
    `<div class="center"><img src="${art.gift}" alt="">还没有奖品，去转动转盘吧！</div>`)
  for (const {activity,createdAt,award} of entries) {
    const row = document.createElement('details')
    row.className = 'entry'
    row.innerHTML = `<summary><b>${statusText[award.status] || '待确认'}</b>${prizeImage(award.prize)}<strong></strong>
      <small></small></summary><small></small>`
    row.querySelector('strong').textContent = awardTitle(award)
    row.querySelector('summary small').textContent =
      (pools[activity]?.name || '活动 '+activity)+' · '+createdAt.slice(0,19).replace('T',' ')
    row.lastChild.textContent = '订单号 '+award.orderId
    content.append(row)
  }
}
$('#rules').onclick = () => open('活动规则',`
  <h3>${pools[pool].name}</h3><p>${pools[pool].rule}</p>
  <p>每日签到可领 20 积分。每 10 积分兑换当前奖池 3 次抽奖机会，每抽一次消耗 1 次。积分通用，次数分池计算。</p>
  <p>每个奖池每日限抽 30 次，每月 300 次，累计 1000 次。每日按北京时间零点重置。</p>
  <small>转盘格数不代表中奖概率。奖励异步发放，可在「我的奖品」查看进度。</small>`)
$('#profile').onclick = () => {
  open('切换用户',`<form><label>演示用户 ID<input required maxlength="64" pattern="[a-z0-9_\\-]{1,64}" autocomplete="off"></label>
    <small>支持 1–64 位小写字母、数字、短横线或下划线。切换后将显示对应用户的积分和奖品。</small>
    <button class="action yellow">进入游戏</button></form>`)
  const input = $('#content input')
  input.value = user
  input.select()
  $('#content form').onsubmit = e => {
    e.preventDefault()
    if (!userId.test(input.value)) return
    user = input.value
    localStorage.setItem('arcade.user',user)
    dialog.close()
    run(loadPlayer)
  }
}
document.querySelectorAll('[data-pool]').forEach(btn => btn.onclick = () => {
  pool = Number(btn.dataset.pool)
  localStorage.setItem('arcade.pool',pool)
  play(659)
  run(loadPlayer)
})
$('#awards').onclick = () => run(history)
$('#refresh').onclick = () => run(async () => { await refresh(); notify('数据已刷新') })
$('#checkin').onclick = checkin
$('#exchange').onclick = exchange
$('#spin').onclick = () => run(draw)
window.addEventListener('focus',() => run(refresh))
showSound()
run(loadPlayer)
