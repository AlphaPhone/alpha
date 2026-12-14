import { alphaMark } from './mark.js';
import { wallpaper } from './silk.js';


import home from './assets/ui/field-home.png';
import question from './assets/ui/field-question.png';
import answer from './assets/ui/field-answer.png';
import draft from './assets/ui/field-assistant.png';
import declined from './assets/ui/field-declined.png';
import opened from './assets/ui/field-opened.png';
import privacy from './assets/ui/solo-privacy.png';
import brief from './assets/ui/solo-brief.png';
import slack from './assets/ui/field-slack.png';
import drive from './assets/ui/field-drive.png';
import inbox from './assets/ui/field-inbox.png';
const sources={inbox,home,question,answer,draft,declined,opened,privacy,brief,slack,drive};
const paper='#fff',ink='#0a0b0e',blue='#0000ff';
const mark = alphaMark;

function surface(scale,width=390) {
  const c=globalThis.document.createElement('canvas');
  c.width=width*scale; c.height=846*scale;
  const g=c.getContext('2d');
  g.scale(scale,scale);
  return g;
}
function render(name, image){
  const wide=name==="tablet", lock=!image;
  const ctx=surface(globalThis.innerWidth<720?2:3,wide?616:390);
  const text=(str,x,y,size,weight=480,color=ink,align='left',family='Public',tracking=-.025)=>{
    ctx.fillStyle=color;
    ctx.font=weight+' '+size+'px '+family;
    ctx.textAlign=align;
    ctx.letterSpacing=(size*tracking)+'px';
    ctx.fillText(str,x,y);
  };
  const box=(x,y,w,h,r,color,stroke,width=1)=>{
    ctx.beginPath();ctx.roundRect(x,y,w,h,r);
    if(color){ctx.fillStyle=color;ctx.fill();}
    if(stroke){ctx.strokeStyle=stroke;ctx.lineWidth=width;ctx.stroke();}
  };
  const dot=(x,y,r,c)=>box(x-r,y-r,2*r,2*r,r,c);
  const path=(d,color,w=1.8)=>{
    ctx.strokeStyle=color;ctx.lineWidth=w;ctx.lineCap='round';ctx.lineJoin='round';
    ctx.stroke(new globalThis.Path2D(d));
  };
  const orb=(x,y,r)=>{
    dot(x,y,r,blue);
    ctx.save();ctx.translate(x-r*.71,y-r*.71);ctx.scale(r/141,r/141);
    ctx.fillStyle=paper;ctx.fill(mark);ctx.restore();
  };
  function status(lock){
    const label=lock?paper:ink;
    if(!lock)text('8:41',29,32,15,640,label);
    for(let i=0;i<4;i++)box(292+4.3*i,31-3*(i+1),2.8,3*(i+1),1.1,label);
    path('M314 22 Q322 15 330 22 M317 25.4 Q322 21 327 25.4 M320.4 29 Q322 27.4 323.6 29',label,2.35);
    box(336,19,23,12,3,null,label,1.25);
    box(338,21,19,8,1.4,label);
    box(360.7,22.5,1.7,5,1,label);
    box(wide?16:129,830,132,4.5,2.25,label);
  }
  function dock(){
    ctx.save();
    ctx.shadowColor='#09124c27';ctx.shadowBlur=44;ctx.shadowOffsetY=14;
    box(20,738,350,66,33,lock?'#ebf0ff26':'#fff',lock?'#e2efff77':'#e6e8f1',1.2);
    ctx.restore();
    orb(54,771,23);
    text('Ask Alpha',91,778,20,450,lock?paper:'#5b5e69');
    const mic=lock?paper:ink;
    box(327,757,10,17,5,null,mic,2.2);
    path('M323 768a9 9 0 0018 0 M332 777v6 M328 783h8',mic,2.4);
  }

  if(lock) {
    ctx.save();
    if(wide)ctx.scale(616/390,1);
    wallpaper(ctx);
    ctx.restore();
    ctx.save();
    if(wide)ctx.translate(113,0);
    path('M190 85v-4a5 5 0 0 1 10 0v4',paper,2);
    box(187,84,16,12,3,paper);
    text('8:41',192,216,115,330,paper,'center','Denton',-.023);
    text('Monday, June 8',195,257,20,480,paper,'center');
    dock();
    ctx.restore();
  }else{
    ctx.fillStyle=paper;
    ctx.fillRect(0,0,390,846);
    const inset=['inbox','brief','drive','slack','privacy'].includes(name);
    if(inset) ctx.drawImage(image,0,38,390,792);
    else ctx.drawImage(image,0,0,390,846);
  }
  if(wide)ctx.translate(226,0);
  status(lock);
  return ctx.canvas;
}

export async function display() {
  const images={}, cached=new Map();
  await Promise.all(Object.entries(sources).map(async ([key,url])=>{
    const img=new globalThis.Image();
    img.src=url; await img.decode();
    images[key]=img;
  }));
  await Promise.all([globalThis.document.fonts.load('300 40px Denton'),globalThis.document.fonts.load('500 16px Public')]);
  return key=>{
    if(!cached.has(key)){
      cached.set(key,render(key,images[key]));
      delete images[key];
    }
    return cached.get(key);
  };
}

export const accessSettings=[
  ['Web',443],['Files',503],['Recent calls and texts',563],['Calendar',623],['Location',731]
].map(([name,row])=>({name,y:38+row*792/844,checked:name!=='Location'}));

export function paintSetting(canvas,setting){
  const ctx=canvas.getContext('2d'), {y,checked}=setting;
  ctx.save();
  ctx.fillStyle='#f3f3f3';
  ctx.fillRect(301,y-20,62,40);
  ctx.fillStyle=checked?'#0000ff':'#e5e5e5';
  ctx.beginPath();
  ctx.roundRect(306,y-15,52,30,15);
  ctx.fill();
  ctx.shadowColor='#0002';ctx.shadowBlur=4;
  ctx.fillStyle='#fff';
  ctx.beginPath();ctx.arc(checked?342:322,y,12.5,0,Math.PI*2);ctx.fill();
  ctx.restore();
}
