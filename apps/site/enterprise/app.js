import { createScene } from './phone.js';
import { display, accessSettings, paintSetting } from './display.js';
import { drawSilk } from './silk.js';
import { setupRoles, roles } from './roles.js';
import { createLauncher } from './launcher.js';
import { setupContact } from './contact.js';
import { stops, clamp, mix, ramp, nearest, interpolate, opacity, cameraPath, contentPath } from './tour.js';

const $=s=>globalThis.document.querySelector(s), all=s=>[...globalThis.document.querySelectorAll(s)];
const stories=all('.story'), header=$('header'), stage=$('#stage'), nav=$('nav'), menu=$('.menu');
const spin=$('#spin'), screen=$('#scene'), turn=$('.turn'), step=$('.step'), foot=$('.foot');
const waves=$('.waves'),silk=$('#silk'),shadow=$('.shadow'), night=$('.night'),deep=$('.deep');
const reduced=globalThis.matchMedia('(prefers-reduced-motion: reduce)');
const mobile=globalThis.matchMedia('(max-width:700px) and (orientation:portrait),(max-aspect-ratio:4/5)');
const opts={os:'home',integrations:'dispatch',security:'review',decision:'',model:'rugged'};
const hardware={
  phone:['Custom phone','Choose the screen size, camera configuration and physical controls around how your team works.'],
  rugged:['Field handheld',$('#device-copy').textContent],
  tablet:['Tablet','Give a crew room for drawings, checklists and signatures. Plan a dock for a vehicle or a shared workbench.']
};
const examples={
  dispatch:$('#integration-copy').textContent,
  slack:'Keep the crew in the loop. Alpha can prepare a Slack update for the dispatch channel with the destination and arrival time.',
  drive:'Bring the work order, equipment manual and site access notes together from Drive. Scope access around what the technician needs.'
};
const securityCopy=$('#security p').textContent;
let width,height,unit,compact,path,bottom=[],goal=0,position=0,index=-1;
let scene,ui,previous=0,lastFrame='',dirty=true,screenMix=null,pose,drag;
let yawAim=0,pitchAim=0,yaw=0,pitch=0,angle=0,turnTarget=0;

let launcher,roleMix;
let devices={tablet:0,server:0,cloud:0,spread:0};
function equipment(key){
  const kind=roles[key].equipment;
  return {
    tablet:Number(kind==='tablet'),server:Number(kind==='hybrid'||kind==='server'),
    cloud:Number(kind==='hybrid'),spread:kind?1:0,
  };
}
function changeRole(key){
  opts.role=key;
  roleMix={time:globalThis.performance.now(),from:devices};
  restartAnimation($('#role-copy'),'refresh');
  $('#announce').textContent=$('#role-copy').textContent;
  measure();
}
function renderRole(now){
  if(!launcher)launcher=createLauncher(ui('home'));
  if(roleMix){
    const t=reduced.matches||!scene.animate?1:clamp((now-roleMix.time)/490);
    const target=equipment(opts.role);
    const swap=roleMix.from.tablet*target.server+roleMix.from.server*target.tablet>.01;
    for(const key of Object.keys(target)){
      const slide=swap && key!=='spread'
        ? (target[key]?ramp(.34,1,t):ramp(0,.66,t)) : ramp(0,1,t);
      target[key]=mix(roleMix.from[key],target[key],slide);
    }
    devices=target;
    launcher.paint(opts.role,clamp(t*1.19));
    scene.refresh(launcher.screen);
    if(t>=1)roleMix=null;
  }else if(!launcher.ready){
    launcher.paint(opts.role,1);
    devices=equipment(opts.role);
  }
  launcher.ready=true;
}
function invalidate(){
  dirty=true;
  if(ui && scene && !scene.animate){
    position=goal;
    angle=turnTarget;
    draw(globalThis.performance.now());
  }
}
function measure(){
  compact=mobile.matches;width=globalThis.innerWidth;height=globalThis.innerHeight;
  unit=Math.max(1,(globalThis.document.documentElement.scrollHeight-height)/stops.at(-1));
  bottom=stories.map(s=>(s.offsetTop+s.offsetHeight)/height);
  path=cameraPath(width,height,compact,bottom,opts);
  invalidate();
}
function clearTurn(){
  angle=0;turnTarget=0;drag=null;
  spin.setAttribute('aria-valuenow','0');
}
function showMenu(open){
  menu.setAttribute('aria-expanded',String(open));
  nav.classList.toggle('open',open);
}
function restartAnimation(el,name){
  if(reduced.matches)return;
  el.classList.remove(name);
  void el.offsetWidth;
  el.classList.add(name);
}
function setScreen(key,value){
  const start=contentPath(stops[index],opts).screen;
  opts[key]=value;
  if(key==='decision' || key==='security'){
    opts.security=key==='decision'?'review':value;
    if(key==='security' && value==='review')opts.decision='';
    $('#security p').textContent=opts.security==='privacy'
      ? 'Define which apps require a prompt before Alpha acts. The agent and its memory live on the device.'
      : value==='declined'?'The draft was declined. Nothing was sent. Choose Review message to inspect it again.'
      : value==='opened'?'The draft is ready in the inbox. Open it to check the recipient and edit the text before sending.'
      : value==='inbox'?'This sample stays on the page. Choose Review message to start again.':securityCopy;
  }
  if(key==='integrations')$('#integration-copy').textContent=examples[value];
  if(key==='model'){
    $('#device-copy').textContent=hardware[value][1];
    clearTurn();restartAnimation(screen,'swap');
  }
  all('[data-model],[data-screen]').forEach(el=>el.setAttribute('aria-pressed',String(
    [opts.os,opts.integrations,opts.security,opts.model].includes(el.dataset.screen||el.dataset.model)
  )));
  measure();
  if(scene?.animate && !reduced.matches && key!=='model')screenMix={start,pose,time:globalThis.performance.now(),index};
  $('#announce').textContent=stories[index].querySelector('p').textContent;
  invalidate();
}
function activate(n){
  if(index===n)return;
  index=n;
  stories.forEach((story,i)=>{story.inert=n!==i;story.classList.toggle('active',i===n)});
  all('nav a').forEach(a=>{
    if(+a.dataset.to===n)a.setAttribute('aria-current','location');
    else a.removeAttribute('aria-current');
  });
  $('.hint').textContent=['Scroll to explore','Integrations','Security','Hardware','Make it yours','Start a project','Back to top'][n];
  step.classList.toggle('up',n===stops.length-1);
  foot.classList.toggle('next-right',n===2||n===4);
  foot.classList.toggle('inside',n>=1&&n<=3);
  $('#announce').textContent=stories[n].querySelector('p').textContent;
}

function seek(n,push=true,reset=true){
  showMenu(false);
  clearTurn();
  screenMix=null;
  if(reset){
    if(n===1)opts.os='home';
    if(n===2){opts.integrations='dispatch';$('#integration-copy').textContent=examples.dispatch;}
    if(n===3){opts.security='review';opts.decision='';$('#security p').textContent=securityCopy;}
    if(n===4){opts.model='rugged';$('#device-copy').textContent=hardware.rugged[1];}
    all('[data-model],[data-screen]').forEach(b=>b.setAttribute('aria-pressed',String(
      [opts.os,opts.integrations,opts.security,opts.model].includes(b.dataset.screen||b.dataset.model)
    )));
  }
  measure();
  position=goal=stops[n];activate(n);
  if(push && globalThis.location.hash!=='#'+stories[n].id){
    try{globalThis.history.pushState({chapter:n},'','#'+stories[n].id)}catch{globalThis.location.hash=stories[n].id}
  }
  globalThis.scrollTo({top:Math.round(unit*goal),behavior:'instant'});
  if(ui)draw(globalThis.performance.now());
  if(push)restartAnimation(stage,'jump');
}
function scrollChange(){
  const target=clamp(globalThis.scrollY/unit,0,stops.at(-1));
  if(Math.abs(target-goal)>.003) {
    if(Math.abs(turnTarget)>Math.PI)angle-=Math.round(angle/(Math.PI*2))*Math.PI*2;
    turnTarget=0;
    spin.setAttribute('aria-valuenow','0');
    screenMix=null;
  }
  goal=target;
  invalidate();
}
function resize(){
  measure();scene?.resize(width,height);scrollChange();
}
const hashIndex=()=>Math.max(0,stories.findIndex(s=>s.id===globalThis.location.hash.slice(1)));
globalThis.history.scrollRestoration='manual';
globalThis.addEventListener('popstate',()=>seek(hashIndex(),false));
globalThis.addEventListener('resize',resize);
globalThis.addEventListener('scroll',scrollChange,{passive:true});
menu.onclick=()=>showMenu(!nav.classList.contains('open'));
globalThis.document.addEventListener('click',e=>{if(!menu.contains(e.target))showMenu(false)});
all('[data-to]').forEach(a=>a.onclick=e=>{
  if(e.metaKey||e.ctrlKey||e.shiftKey||e.altKey)return;
  e.preventDefault();seek(+a.dataset.to);
});
all('[data-screen]').forEach(b=>b.onclick=()=>setScreen(['','os','integrations','security'][index],b.dataset.screen));
all('[data-model]').forEach(b=>b.onclick=()=>setScreen('model',b.dataset.model));
step.onclick=()=>seek((index+1)%stops.length);
opts.role=setupRoles(changeRole);
setupContact(()=>index===4?hardware[opts.model][0]:index>=1&&index<=3?'Alpha OS and integrations':'Custom OS and hardware');
globalThis.document.addEventListener('keydown',e=>{
  if(e.key==='Escape')showMenu(false);
  if($('dialog[open]') || e.target===spin || e.altKey||e.ctrlKey||e.metaKey)return;
  const actions={Home:0,End:stops.length-1,PageDown:index+1,PageUp:index-1,ArrowDown:index+1,ArrowUp:index-1};
  if(Object.hasOwn(actions,e.key)){e.preventDefault();seek(clamp(actions[e.key],0,stops.length-1));}
});

const pi=Math.PI;
function rotate(turns){
  turnTarget=turns;
  spin.setAttribute('aria-valuenow',String(Math.round((turnTarget*180/pi%360+360)%360)%360));
  invalidate();
}
turn.onclick=()=>rotate(Math.cos(turnTarget)>0?pi:0);
spin.onkeydown=e=>{
  if(e.key==='ArrowRight'||e.key==='ArrowLeft'){
    e.preventDefault();rotate(turnTarget+(e.key==='ArrowRight'?pi/6:-pi/6));
  }
  if(e.key==='Home'||e.key==='Escape'){e.preventDefault();rotate(0)}
};
spin.onpointerdown=e=>{
  if(e.button!==0)return;
  spin.setPointerCapture(e.pointerId);
  drag={x:e.clientX,y:e.clientY,initial:turnTarget};
};
spin.onpointermove=e=>{
  if(drag)rotate(drag.initial+(e.clientX-drag.x)*pi/(pose.size*height*.52));
};
spin.onlostpointercapture=()=>{drag=null};
spin.onpointerup=e=>{
  if(drag && Math.hypot(e.clientX-drag.x,e.clientY-drag.y)<6){
    if(Math.cos(pose.yaw)<0)rotate(0);
    else if(index===0)seek(1);
    else if(index===4)rotate(pi);
  }
  drag=null;
};
globalThis.addEventListener('pointermove',e=>{
  if(!drag && e.pointerType==='mouse'){
    pitchAim=(e.clientY/height-.5)*.105;
    yawAim=(e.clientX/width-.5)*.17;
  }
});
globalThis.document.documentElement.onpointerleave=()=>{pitchAim=yawAim=0;};

function hotSpot(label,fn){
  const button=globalThis.document.createElement('button');
  button.setAttribute('aria-label',label);
  button.onclick=fn;button.hidden=true;$('.hotspots').append(button);
  return button;
}
function finishSample(message){
  setScreen('decision','');
  $('#security p').textContent=message+' This is an example. Nothing was sent or saved.';
  $('#announce').textContent=$('#security p').textContent;
  measure();
}
function switchTarget(setting){
  const label=setting.name==='Location'?'Share location in the sample':'Ask before using '+setting.name;
  const button=hotSpot(label,()=>{
    setting.checked=!setting.checked;
    button.setAttribute('aria-checked',String(setting.checked));
    const canvas=ui('privacy');
    paintSetting(canvas,setting);
    scene.refresh(canvas);
    invalidate();
    $('#announce').textContent=label+(setting.checked?' on':' off');
  });
  button.setAttribute('role','switch');
  button.setAttribute('aria-checked',String(setting.checked));
  return ['privacy',300,setting.y-21,65,42,button];
}
const hotspots=[
  ...accessSettings.map(switchTarget),
  ['inbox',314,56,70,35,hotSpot('Simulate sending sample',()=>finishSample('You confirmed the dispatch update.'))],
  ['inbox',17,590,120,38,hotSpot('Simulate saving sample',()=>finishSample('You chose to keep the draft for later.'))],
  ['inbox',155,590,80,38,hotSpot('Set sample aside',()=>setScreen('decision',''))],
  ['home',202,292,72,93,hotSpot('Show the daily brief',()=>setScreen('os','brief'))],
  ['brief',10,44,44,50,hotSpot('Return to the launcher',()=>setScreen('os','home'))],
  ['home',204,192,70,92,hotSpot('Review the dispatch message',()=>seek(3))],
  ['home',112,609,73,94,hotSpot('Review app access',()=>{seek(3);setScreen('security','privacy')})],
  ['draft',166,595,82,36,hotSpot('Decline sample draft',()=>setScreen('decision','declined'))],
  ['draft',255,595,103,36,hotSpot('Open sample draft',()=>setScreen('decision','opened'))],
  ['opened',251,614,107,36,hotSpot('Open sample inbox',()=>setScreen('decision','inbox'))],
  ['inbox',10,44,40,56,hotSpot('Back to review',()=>setScreen('decision',''))],
  ['home',25,59,280,115,hotSpot('Read the next work order',()=>seek(2))],
  ['home',24,294,72,82,hotSpot('Show the Slack example',()=>{seek(2);setScreen('integrations','slack')})],
  ['home',288,507,75,80,hotSpot('Show the Drive example',()=>{seek(2);setScreen('integrations','drive')})],
];
function updateTargets(name,opacity){
  const threshold=compact?bottom[index]*height:header.offsetHeight;
  for(const [screenKey,x,y,w,h,button] of hotspots){
    if(name!==screenKey||opacity<.93||screenMix||!scene.project){
      button.hidden=true;continue;
    }
    const [left,top]=scene.project(x,y),[right,end]=scene.project(x+w,y+h);
    button.hidden=top<threshold||end>height+12;
    if(!button.hidden)Object.assign(button.style,{left:left+'px',top:top+'px',width:(right-left)+'px',height:(end-top)+'px',transform:'rotate('+(-pose.roll)+'rad)'});
  }
}
function draw(now){
  const motion=!reduced.matches;
  const p=motion?position:stops[nearest(position)];
  activate(nearest(p));
  const shot=interpolate(path,p);
  const vis=opacity(index,p);
  const inHand=(index===0||index===4)?vis:0;
  const breathe=motion?Math.sin(now*.0013)*inHand:0;
  const model=p>(opts.model==='rugged'?6.28:7.06)&&p<(opts.model==='rugged'?8.94:8.81)?opts.model:'phone';
  const content=contentPath(p,opts);
  let {screen:source,next,amount,lift}=content;
  if(screenMix){
    const t=ramp(0,310,now-screenMix.time);
    if(t>=1||screenMix.index!==index)screenMix=null;
    else{
      next=source;source=screenMix.start;amount=t;lift=0;
      const from=screenMix.pose;
      if(from)[from.x,from.y,from.size,from.focus,from.pitch,from.yaw,from.roll]
        .forEach((v,i)=>{shot[i]=mix(v,shot[i],t)});
    }
  }
  const roleFrame=ramp(8.96,9.73,p)*(1-ramp(10.29,10.87,p));
  if(roleMix||source==='roles'||next==='roles')renderRole(now);
  const screens=name=>name==='roles'?launcher.screen:ui(name);
  const spread=scene.animate?roleFrame*devices.spread:0;
  shot[2]=mix(shot[2],Math.min(shot[2],width/height*(compact?.90:.405)),spread);
  shot[0]-=spread*((compact?.218:.19)*shot[2]*height/width+(compact?0:.013));
  const [x,y,size,focus,rx,ry,rz]=shot;
  pose={x,y:y+breathe*.0045,focus,size,model,assembly:ramp(6.97,7.51,p)*(1-ramp(8.19,8.86,p)),
    companions:roleFrame?{role:opts.role,devices,weight:roleFrame,time:motion?now:0}:null,
    pitch:rx+pitch*inHand,yaw:ry+yaw*inHand+angle*inHand,
    roll:rz+breathe*.008,screen:screens(source),next:next?screens(next):null,amount,lift};
  const show=1-ramp(10.41,10.85,p);
  if(show>0)scene.update(pose);
  screen.style.opacity=show;
  screen.style.setProperty('--device-x',x*100+'%');
  if(compact && index>0 && index<4 && vis>.01){
    const edge=bottom[index]*vis*100;
    screen.style.maskImage='linear-gradient(transparent '+edge+'%,black '+(edge+3)+'%)';
  }else screen.style.maskImage='';
  spin.hidden=inHand<.78;
  turn.disabled=spin.hidden;
  if(!spin.hidden){
    Object.assign(spin.style,{left:x*100+'%',top:pose.y*100+'%',height:size*100+'%',
      width:(size*height*(model==='tablet'?.75:.54))+'px',transform:'translate(-50%,-50%) rotate('+(-pose.roll)+'rad)'});
  }
  updateTargets(content.screen,vis);
  const dark=ramp(4.88,5.45,p)*(1-ramp(7.16,7.56,p));
  const close=ramp(10.53,11.04,p);
  globalThis.document.body.classList.toggle('dark',dark>.54||close>.56);
  night.style.opacity=dark;
  deep.style.opacity=close;
  header.style.setProperty('--frost',ramp(.16,.52,p)*(1-ramp(7.28,7.64,p)));
  $('#progress').style.transform='scaleX('+p/stops.at(-1)+')';
  $('#progress').style.opacity=(1-ramp(7.3,7.65,p))*.75;
  const tx=motion?yaw*22+breathe*.6:0, ty=motion?pitch*19+breathe*.7:0;
  const density=mix(.32,1,Math.max(inHand,roleFrame*.15,(1-vis)*.48))*(1-close*.36);
  const waveLeft=ramp(2.48,3.32,p)*(1-ramp(4.52,5.06,p))+ramp(6.44,7.24,p)*(1-ramp(8.25,8.95,p));
  silk.style.opacity=1-waveLeft;
  mirror.style.opacity=waveLeft;
  waves.style.opacity=density;
  waves.style.transform='translate3d('+tx+'%,'+((compact?9:0)+ty+close*5)+'%,0) scale('+(1+.19*(1-inHand))+')';
  Object.assign(shadow.style,{left:x*100+'%',top:(pose.y+size*.553)*100+'%',opacity:(1-.35*breathe)*Math.max(inHand,roleFrame*.51)});
  stories.forEach((section,n)=>{
    const alpha=opacity(n,p);
    const top=compact&&n<stops.length-1?'0%':'-50%';
    section.style.opacity=alpha;
    section.style.visibility=alpha>.001?'visible':'hidden';
    section.style.transform='translate3d(0,calc('+top+' + '+(stops[n]<p?-1:1)*(1-alpha)*(compact?24:48)+'px),0)';
  });
  foot.style.opacity=vis;
  step.disabled=vis<.7;
}
function loop(now){
  const dt=Math.min(104,now-previous);previous=now;
  const damp=speed=>reduced.matches?1:1-Math.exp(-dt*speed);
  position=mix(position,goal,damp(.015));
  if(Math.abs(position-goal)<.00035)position=goal;
  const motion=reduced.matches?0:1;
  yaw=mix(yaw,yawAim*motion,damp(.0045));
  pitch=mix(pitch,pitchAim*motion,damp(.0045));
  angle=mix(angle,turnTarget,damp(drag?.035:.011));
  const frame=[position,angle.toFixed(4),motion].join();
  if(dirty||frame!==lastFrame||screenMix||roleMix||motion&&(index===0||index===4||index===5&&devices.cloud>0)){
    draw(now);dirty=false;lastFrame=frame;
  }
}

const mirror=silk.cloneNode();
async function start(){
  const images=display();
  try{scene=createScene(screen)}
  catch{
    const card=globalThis.document.createElement('canvas');
    screen.append(card);card.width=1170;card.height=2538;
    card.style='position:absolute;border-radius:14%/6.7%;border:6px solid #0b0d10;box-shadow:0 0 0 3px #9c9fa9';
    let last;
    scene={resize(){},refresh(){last=null},update({x,y,size,focus,yaw,roll,screen,next,amount,model}){
      const image=next&&amount>.5?next:screen;
      if(image!==last)card.getContext('2d').drawImage(image,0,0,1170,2538);
      last=image;
      Object.assign(card.style,{height:size*height+'px',width:size*height*(model==='tablet'?.73:.47)+'px',
        left:x*100+'%',top:y*100+'%',transform:'translate(-50%,'+(-focus*100)+'%) perspective(1700px) rotateZ('+(-roll)+'rad) rotateY('+yaw+'rad)'});
    },project(x,y){
      const b=card.getBoundingClientRect();
      return [b.left+x*b.width/390,b.top+y*b.height/846];
    }};
  }
  drawSilk(silk);
  mirror.removeAttribute('id');mirror.className='reverse';
  mirror.width=silk.width;mirror.height=silk.height;
  mirror.getContext('2d').drawImage(silk,0,0);
  waves.append(mirror);
  ui=await images;
  resize();seek(hashIndex(),false);
  scene.animate?.(loop);
}
start();
