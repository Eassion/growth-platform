// Draw at the scene's native pixel grid. Reflow the horizon on narrow screens.
const canvas = document.querySelector('#landscape')
const ctx = canvas.getContext('2d')

function paint() {
  const size = canvas.clientWidth < 700 ? 3 : 4
  const w = canvas.width = Math.ceil(canvas.clientWidth / size)
  const h = canvas.height = Math.ceil(canvas.clientHeight / size)
  let seed = 17
  const random = n => {
    seed = seed * 16807 % 2147483647
    return Math.floor(seed / 2147483647 * n)
  }
  function box(x,y,width,height,color) {
    ctx.fillStyle = color
    ctx.fillRect(Math.round(x), Math.round(y), Math.round(width), Math.round(height))
  }
  const sky = ctx.createLinearGradient(0,0,0,h*.86)
  sky.addColorStop(0, '#60c3ff')
  sky.addColorStop(.63, '#9ceaff')
  sky.addColorStop(1, '#fffbd2')
  box(0,0,w,h,sky)

  // Build stepped cloud silhouettes from overlapping lobes.
  function cloud(x,y,scale) {
    const lobes = [[5,0,5],[13,2,8],[21,5,10],[28,4,8],[35,1,6],[41,0,4]]
    const unit = Math.max(1, Math.round(scale))
    for (let j=0; j<45; j++) {
      let top = 0
      for (const [cx,cy,r] of lobes) {
        if (Math.abs(j-cx)<=r) top=Math.max(top,cy+Math.sqrt(r*r-(j-cx)**2))
      }
      const height = Math.floor(top*scale/unit)*unit
      const left = x+Math.floor(j*scale)
      const width = Math.ceil(scale)
      box(left,y-height,width,height+unit,'#bcf0ff')
      const shadow = Math.round((1.6+Math.sin(j*.42))*scale)
      box(left,y-height,width,Math.max(0,height-shadow),'#fffef4')
    }
    box(x-4,y+1,12*scale,unit,'#e9ffff')
    box(x+17*scale,y+3*unit,14*scale,unit,'#dafaff')
    box(x+39*scale,y-1,10*scale,unit,'#fffef4')
  }
  const scale = Math.min(1.55,w/212)
  cloud(w*.08-15*scale,h*.21,scale)
  cloud(w*.9-16*scale,h*.28,scale*1.14)
  cloud(w*.73,h*.115,scale*.49)
  cloud(w*.24,h*.34,scale*.45)
  cloud(-28*scale,h*.5,scale*1.55)
  cloud(w-32*scale,h*.56,scale)
  for(let i=0;i<w/14;i++){
    const x=random(w), y=random(h*.6)
    box(x,y,random(8)+3,1,'#ffffff55')
  }
  for (const [px,py] of [[.04,.31],[.19,.12],[.84,.14],[.96,.39],[.13,.52],[.62,.33],[.77,.43],[.25,.25]]) {
    const x=w*px, y=h*py
    box(x,y-2,1,5,'#fffeda')
    box(x-1,y,3,1,'#fffeda')
  }

  const ground = h-Math.min(19,Math.round(h*.085))
  // Mountains with alternating ridges and sunlit edges.
  for(let layer=0;layer<3;layer++) {
    let peak = -6
    const colors = [
      ['#b4f1f4','#95e0ef','#d2f8ef'], ['#81e0de','#60ccd4','#a0eee0'],
      ['#70d8ae','#4cc2ae','#9becca']
    ][layer]
    while(peak<w+30) {
      const high = (h*.235 + random(22) - layer*h*.071)*Math.min(1,w/260)
      const radius = high*(.58+random(28)/100)
      for(let dx=-Math.ceil(radius);dx<=radius;dx++){
        const slope = dx/radius
        const hh = Math.round(high*Math.sqrt(Math.max(0,1-slope*slope)))
        const shade = dx>Math.sin(hh*.18)*2+1
        box(peak+dx,ground-hh,1,hh+3,shade?colors[1]:colors[0])
        if (!shade) box(peak+dx,ground-hh,1,2,colors[2])
        if (hh>12 && random(8)===1) box(peak+dx,ground-hh+6,1,3,colors[2])
      }
      peak += Math.max(15,Math.round(radius*1.6))
    }
  }
  function bush(x,y,r) {
    for(let dx=-r;dx<=r;dx++){
      const hh=Math.floor(Math.sqrt(r*r-dx*dx))
      box(x+dx,y-hh,1,hh+r,'#299e85')
      box(x+dx,y-hh+1,1,hh,'#63d463')
      if (dx<r*.55) box(x+dx,y-hh+1,1,Math.min(3,hh),'#adf263')
      if (hh>5 && random(4)===0) box(x+dx,y-hh+5,1,2,'#41be67')
    }
  }
  for(let x=-4;x<w+10;x+=8) {
    const r = 6+random(6)+Math.round(8*(2*x/w-1)**4)
    bush(x,ground-1-r*.3,r)
  }
  box(0,ground,w,h-ground,'#88de4a')
  box(0,ground,w,1,'#349861')
  box(0,ground+1,w,2,'#d2fa61')
  for (let i=0;i<w*.55;i++){
    const x=random(w),y=ground+3+random(h-ground)
    const c=random(2)?'#b7f456':'#58c752'
    box(x,y,random(4)+1,1,c)
    if(random(2)) box(x-1,y-1,1,1,c)
  }
  function flower(x,y,color) {
    box(x,y,1,6,'#2a994f')
    box(x-2,y+3,2,1,'#2a994f')
    box(x+1,y+4,2,1,'#2a994f')
    box(x-1,y-2,3,5,color)
    box(x-2,y-1,5,3,color)
    box(x,y-1,1,2,'#ffb32e')
  }
  for(let x=5;x<w;x+=12+random(24)){
    flower(x,ground+random(h-ground-3)-3,['#fffde6','#ff8e97','#fff978'][random(3)])
  }
}
new ResizeObserver(paint).observe(canvas)
