import {roles} from './roles.js';
import {mix,ramp} from './tour.js';

const ink='#0b0e16', white='#fff', blue='#0000ff', mist='#f1f3fa';
const heights={graphic:282,detail:142,apps:190};
const details={
  courier:['9:00 – 9:15 AM','Harbor Center','East gate  ·  Code 2840'],
  retail:['Available nearby','North store','3 in stock  ·  0.6 mi'],
  site:['Room 204','Walkthrough','2 of 5 checks complete'],
  producer:['Edit notes','Take 03','Marker saved at 01:42'],
  picker:['Rush order  ·  3 items','Bin A–14','Aisle 2  ·  Shelf 3'],
  admin:['On-site server','Logs stay local','Only totals sync to the cloud'],
};

function widget(key,type){
  const canvas=globalThis.document.createElement('canvas');
  canvas.width=696;canvas.height=heights[type]*2;
  const ctx=canvas.getContext('2d');
  ctx.scale(2,2);
  ctx.lineCap='round';ctx.lineJoin='round';
  const text=(str,x,y,size,color=ink,weight=540,align='left',font='Public')=>{
    ctx.fillStyle=color;ctx.font=weight+' '+size+'px '+font;
    ctx.letterSpacing=(-size*.024)+'px';ctx.textAlign=align;ctx.fillText(str,x,y);
  };
  const box=(x,y,w,h,r,color)=>{
    ctx.fillStyle=color;ctx.beginPath();ctx.roundRect(x,y,w,h,r);ctx.fill();
  };
  const line=(path,color,width)=>{
    ctx.strokeStyle=color;ctx.lineWidth=width;ctx.stroke(new globalThis.Path2D(path));
  };
  const dot=(x,y,r,c)=>box(x-r,y-r,r*2,r*2,r,c);
  ctx.beginPath();ctx.roundRect(0,0,348,heights[type],30);ctx.clip();
  const icon=(x,y,color)=>{
    ctx.save();ctx.translate(x,y);ctx.scale(1.18,1.18);line(roles[key].icon,color,1.8);ctx.restore();
  };
  if(type==='detail'){
    const solid=['courier','retail','picker'].includes(key);
    const fg=solid?white:ink, accent=solid?'#d7e1ff':blue;
    const [label,title,body]=details[key];
    box(0,0,348,142,0,solid?blue:mist);
    text(label,22,34,17,accent,560);icon(293,17,accent);
    text(title,22,82,key==='picker'?46:36,fg,330,'left','Denton');
    text(body,23,117,18,fg,480);
    if(key==='site'){
      box(222,106,105,9,5,'#dbe0ee');box(222,106,42,9,5,blue);
    }
    return canvas;
  }
  box(0,0,348,282,0,mist);
  switch(key){
    case 'courier':{
      box(0,0,348,282,0,'#e2e8ed');
      ctx.save();ctx.translate(50,174);ctx.rotate(-.4);
      box(17,-114,56,60,9,'#acdcca');box(158,17,93,56,8,'#b0e0ce');
      for(let x=-100;x<430;x+=60)line('M'+x+' -260v520',white,8);
      for(let y=-222;y<240;y+=54)line('M-190 '+y+'h700',white,8);
      line('M-74 123L38 15L119 15L290 -182',white,18);
      line('M-25 85 L20 40 V-6 H140 V-60 H230',white,17);
      line('M-25 85 L20 40 V-6 H140 V-60 H230',blue,10);
      dot(-25,85,24,'#6370ff42');dot(-25,85,15,white);dot(-25,85,10,blue);
      dot(230,-60,17,white);dot(230,-60,12,blue);dot(230,-60,4,white);
      ctx.restore();
      box(17,16,131,46,23,white);text('12 min',82,47,24,blue,630,'center');
      box(213,220,118,44,22,ink);text('Stop 2',272,249,20,white,580,'center');
      break;
    }
    case 'retail':{
      text('Canvas tote',23,41,25);
      text('Cobalt',24,68,17,'#52576c',470);
      const bag=ctx.createLinearGradient(90,115,247,240);
      bag.addColorStop(0,'#355aff');bag.addColorStop(.43,'#0a2cff');bag.addColorStop(1,'#0000a5');
      line('M139 145V95a35 35 0 0 1 70 0v50',blue,11);
      ctx.fillStyle=bag;ctx.fill(new globalThis.Path2D('M108 117H240L254 243Q255 250 246 250H102Q93 250 94 243Z'));
      line('M139 120v118M209 120v118','#97afff55',3);
      line('M111 125H237','#9aa7ff',1.5);
      [blue,'#dfaa7b','#141620'].forEach((c,i)=>dot(306,104+i*40,13,c));
      ctx.beginPath();ctx.arc(306,104,17,0,Math.PI*2);ctx.strokeStyle=blue;ctx.lineWidth=2;ctx.stroke();
      break;
    }
    case 'site':{
      box(0,0,348,282,0,'#081fc5');
      for(let i=0;i<350;i+=20)line('M'+i+' 0v282M0 '+i+'h350','#6988ff75',1);
      text('Room 204',22,43,25,white);
      text('Rev. 04',321,40,16,'#c4d2ff',540,'right');
      line('M31 72H316V251H31ZM31 161h77v90M108 161h52m48 0h108M232 72v89M91 72v45H31',white,5);
      line('M160 161v-48a48 48 0 0 1 48 48','#ffee55',3);
      line('M160 161h48','#ffee55',6);
      dot(184,161,26,'#ffff662b');dot(184,161,7,'#ffee55');
      break;
    }
    case 'producer':{
      box(0,0,348,282,0,'#0c1022');
      dot(29,33,7,'#ff6650');text('Take 03',46,40,21,white);
      text('01:42',322,40,21,white,530,'right');
      for(let i=0;i<59;i++){
        const h=7+Math.abs(Math.sin(i*.28)*Math.cos(i*.059))*(42+66*(.5+.5*Math.sin(51*i)));
        box(14+5.5*i,137-h/2,3.3,h,1.7,i<34?'#9cb9ff':'#505586');
      }
      line('M201 70V204','#ffce60',3);
      ctx.fillStyle='#ffce60';ctx.fill(new globalThis.Path2D('M200 68h29l-7 9 7 9h-29Z'));
      box(23,220,302,43,22,blue);
      text('Add marker',174,248,18,white,540,'center');
      break;
    }
    case 'picker':{
      text('Scan item',23,42,25);text('1 of 3',322,42,17,blue,600,'right');
      box(22,65,304,165,16,white);
      for(let x=44,i=1;x<300;i++){
        const w=2+((i*i*5+i)%7);
        box(x,86,w,94,0,ink);x+=w+2+i%4;
      }
      text('0  4201  87642  8',174,211,19,ink,490,'center');
      line('M15 142h318',blue,3);
      text('Scanner ready',174,261,17,blue,590,'center');
      break;
    }
    case 'admin':{
      box(0,0,348,282,0,blue);
      text('Fleet rollout',24,43,25,white);
      icon(293,20,white);
      for(const [end,color] of [[1,'#4c63ff'],[.94,white]]){
        ctx.beginPath();ctx.arc(105,160,70,-Math.PI/2,Math.PI*(2*end-.5));
        ctx.strokeStyle=color;ctx.lineWidth=13;ctx.stroke();
      }
      text('94%',104,173,39,white,590,'center');
      text('235',206,141,42,white,580);
      text('of 250',207,174,24,'#ccdbff',460);
      text('phones',207,200,21,'#ccdbff',460);
      break;
    }
  }
  return canvas;
}

function layout(key){
  let top=61;
  const items=[];
  for(const type of roles[key].layout){
    if(type==='apps'){
      roles[key].shortcuts.forEach((app,i)=>items.push({
        name:'app'+app,app,x:16+89.5*(i%4),y:top+96*Math.floor(i/4),
      }));
    }else items.push({name:key+type,image:widget(key,type),x:21,y:top});
    top+=heights[type]+17;
  }
  return items;
}

export function createLauncher(home){
  const screen=globalThis.document.createElement('canvas');
  screen.dataset.live='true';
  screen.width=780;screen.height=1692;
  const ctx=screen.getContext('2d');
  ctx.scale(2,2);
  const unit=home.width/390;
  let current,targets=[],previous=[],snapshot;
  function paint(key,amount){
    if(key!==current){
      previous=targets;
      targets=layout(key);
      if(snapshot)previous=snapshot;
      current=key;
    }
    const t=ramp(0,1,amount);
    ctx.drawImage(home,0,0,390,846);
    ctx.fillStyle=white;ctx.fillRect(0,48,390,679);
    ctx.save();ctx.beginPath();ctx.rect(0,48,390,676);ctx.clip();
    function draw(item,opacity){
      ctx.globalAlpha=opacity;
      if(item.image)ctx.drawImage(item.image,item.x,item.y,348,item.image.height/2);
      else {
        const col=item.app%4,row=Math.floor(item.app/4);
        ctx.drawImage(home,(17+89.5*col)*unit,(190+104.6*row)*unit,88*unit,92*unit,item.x,item.y,88,92);
      }
    }
    if(t<1)for(const item of previous){
      if(!targets.some(next=>next.name===item.name))draw({...item,y:item.y-t*26},(1-t)**2);
    }
    snapshot=targets.map(item=>{
      const before=previous.find(old=>old.name===item.name);
      const start=before||{x:item.x,y:item.y+36};
      const pos={...item,x:mix(start.x,item.x,t),y:mix(start.y,item.y,t)};
      draw(pos,before?1:t);
      return pos;
    });
    if(t===1){previous=[];snapshot=null}
    ctx.restore();
    return screen;
  }
  return {screen,paint};
}
