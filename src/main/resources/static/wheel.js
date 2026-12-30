import { art } from './sprites.js'

export const pools = {
  1: {
    name:'积分奖池', slots:[103,101,102,101,103,102,101,102],
    rule:'累计完成 2 次抽奖后，有机会抽到 100 积分。余额满 100 积分时，进入更高中奖权重的奖池。未解锁或库存用尽时发放 1 积分。'
  },
  2: {
    name:'优惠券池', slots:[202,201,202,201,202,201,202,201],
    rule:'每天前两次抽奖各得 1 积分，第 3 次起获得 10 元优惠券。券发完后改发 1 积分。'
  },
  3: {
    name:'惊喜奖池', slots:[303,301,302,301,304,301,302,301],
    rule:'可抽中 1 至 10 随机积分、额外 2 次抽奖机会、7 天会员或纪念杯。每天第 3 次起有机会获得纪念杯。未解锁或库存用尽时发放随机积分。'
  }
}
const prizes = {
  101:['coin','1 积分'], 102:['coin','5 积分'], 103:['coin','100 积分'],
  201:['coin','1 积分'], 202:['coupon','10 元券'],
  301:['coin','随机积分'], 302:['ticket','再抽 2 次'], 303:['crown','7 天会员'], 304:['mug','纪念杯']
}
export function prizeImage(id) {
  const kind = prizes[id]?.[0] || 'gift'
  return `<img src="${art[kind]}" data-kind="${kind}" alt="">`
}
const disc = document.querySelector('#disc')
const wheel = document.querySelector('.wheel')
document.querySelector('#lights').innerHTML = Array.from({length:32}, (_,i) =>
  `<i style="transform:rotate(${i*11.25}deg)"></i>`).join('')

let angle = 0
export function renderWheel(pool) {
  angle = 0
  disc.style.transform = ''
  disc.innerHTML = pools[pool].slots.map((id,i) => {
    const rad = i * Math.PI / 4
    const x = 50 + 34 * Math.sin(rad)
    const y = 50 - 34 * Math.cos(rad)
    return `<div class="prize" style="left:${x}%;top:${y}%">${prizeImage(id)}${prizes[id][1]}</div>`
  }).join('')
}

// The server decides the prize. Choose only between equivalent visual positions.
export async function rotateTo(pool,id) {
  const slots = pools[pool].slots.flatMap((prize,i) => prize === id ? [i] : [])
  if (!slots.length) return
  const slot = slots[Math.floor(Math.random()*slots.length)]
  const target = 1080 + (360 - slot*45 - angle) % 360 + angle
  const reduced = matchMedia('(prefers-reduced-motion: reduce)').matches
  const timing = { duration:reduced ? 0 : 2900, easing:'cubic-bezier(.15,.55,.16,1)' }
  const turn = (node,sign) => node.animate([angle,target].map(value =>
    ({transform:`rotate(${value*sign}deg)`})),timing)
  wheel.classList.add('spinning')
  const animation = turn(disc,1)
  for (const icon of disc.children) turn(icon,-1)
  await animation.finished
  angle = target % 360
  disc.style.transform = `rotate(${angle}deg)`
  for (const icon of disc.children) icon.style.transform = `rotate(${-angle}deg)`
  wheel.classList.remove('spinning')
}
