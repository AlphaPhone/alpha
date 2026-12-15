function ribbon(ctx, edge, far, count, width, color, arc = 0, skew = 0) {
  const v = new Array(edge.length);
  for (let i = 0; i <= count; i++) {
    const t = i / count, u = 0.5 - 0.5 * Math.cos(t * Math.PI);
    for (let j = 0; j < v.length; j++) {
      v[j] = edge[j] + (far[j] - edge[j]) * u + Math.sin(Math.PI*u) * (j%2 ? arc : skew);
    }
    ctx.beginPath();
    ctx.moveTo(v[0],v[1]);
    for (let j=2;j<v.length;j+=6) ctx.bezierCurveTo(...v.slice(j,j+6));
    ctx.lineWidth = width;
    ctx.strokeStyle = typeof color === 'function' ? color(t) : color;
    ctx.stroke();
  }
}
function fill(g, ...stops) {
  for (let i=0; i<stops.length; i++) {
    const stop=stops[i];
    if (Array.isArray(stop)) g.addColorStop(...stop);
    else g.addColorStop(i/(stops.length-1),stop);
  }
  return g;
}
export function drawSilk(canvas) {
  const ctx = canvas.getContext('2d');
  canvas.width = 3000;
  canvas.height = 1820;
  ctx.scale(2,2);
  const thread = (...args) => ribbon(ctx,...args);
  const grad = (...colors) => fill(ctx.createLinearGradient(0,0,1500,0), ...colors);
  const mist = grad('#9baaff12','#5873ff15','#557dff48','#6c93ff83','#e0f1ffb8');
  const blue = grad('#bbcaff20','#9cb5ff35','#4668ff64','#1c40ff90','#3765ffa6');
  const white = grad('#ffffff00','#ffffff60','#fffffff0','#ffffffcd','#ffffffff');
  const a = [-50,691, 280,882,506,820,795,677, 1110,520,1220,472,1560,82];
  const b = [-50,916, 374,623,526,952,808,761, 1138,537,1246,240,1560,432];
  const c = [-50,552, 225,883,528,845,810,725, 1174,571,1210,739,1560,195];
  const d = [-50,961, 270,649,543,630,829,745, 1111,865,1337,539,1560,252];
  const e = [-50,1040, 260,701,516,672,826,791, 1154,918,1337,589,1560,540];
  const f = [-50,886, 265,634,541,893,810,783, 1063,680,1293,626,1560,462];
  ctx.save();
  ctx.globalAlpha=.28;
  thread(a,b,50,5,mist,-82,8);
  thread(c,e,54,3,blue,12,0);
  ctx.restore();
  thread(a,b,84,.67,blue,-77,4);
  thread(a,c,65,.66,mist,-12,-19);
  thread(c,b,64,.72,white,52,-19);
  thread(d,e,69,.72,mist,1,6);
  thread(c,d,80,.85,blue,62,-25);
  thread(c,f,61,.92,white,33,5);
  thread(f,e,84,.8,white,61,25);
  thread(b,e,60,.65,blue,-38,49);
  thread(d,f,48,.65,white,-29,-45);
}

export function wallpaper(ctx) {
  ctx.fillStyle=fill(ctx.createLinearGradient(60,0,315,846),
    '#040927','#08156a','#002bff','#0015bc','#03053b','#02051b');
  ctx.fillRect(0,0,390,846);
  const halo=(x,y,r,ink)=>{
    ctx.fillStyle=fill(ctx.createRadialGradient(x,y,0,x,y,r),ink,'rgba(0,25,240,0)');
    ctx.fillRect(0,0,390,846);
  };
  halo(402,282,274,'#00a5ff');
  halo(53,508,227,'#185dff');
  halo(390,555,260,'#061dfc');
  const thread = (...args) => ribbon(ctx,...args);
  const grad = (...colors) => fill(ctx.createLinearGradient(0,0,390,0), ...colors);
  const blue = grad('#0038f9','#668dff','#86d9ff','#265eff');
  const bright = grad('#fff','#b2efff','#89acff','#fdffff');
  const a=[-70,213,129,651,237,481,472,48];
  const b=[-80,267,92,746,293,187,478,408];
  const c=[-62,500,117,168,246,907,471,269];
  const d=[-70,616,122,380,238,860,474,394];
  const e=[-60,675,112,764,263,644,466,250];
  const f=[-38,435,116,717,332,429,438,179];
  const g=[-51,750,186,451,238,636,462,459];
  ctx.save();
  ctx.globalCompositeOperation='screen';
  ctx.globalAlpha=.42;
  thread(a,b,86,.38,blue,-82,-44);
  thread(a,f,81,.42,blue,-18,4);
  thread(b,c,111,.56,blue,38,6);
  ctx.save();
  ctx.globalAlpha=.13;
  thread(a,f,32,2,blue,-18,4);
  thread(c,d,32,2,blue,29,-23);
  ctx.restore();
  ctx.globalAlpha=.84;
  thread(a,f,71,.44,bright,24,25);
  thread(c,d,105,.38,bright,-19,-42);
  thread(b,c,60,.5,blue,35,27);
  ctx.globalAlpha=.56;
  thread(d,e,65,.54,blue,-15,12);
  thread(e,g,82,.45,blue,22,5);
  ctx.globalAlpha=.74;
  thread(f,e,77,.4,bright,55,-35);
  ctx.restore();
  ctx.fillStyle=fill(ctx.createLinearGradient(0,0,0,846),'#01083530','#00021f00','#00042500','#00042488');
  ctx.fillRect(0,0,390,846);
}
