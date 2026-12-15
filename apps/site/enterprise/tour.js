export const stops=[0,2,4,6,7.9,9.95,11.42];
export const clamp=(v,a=0,b=1)=>Math.max(a,Math.min(b,v));
export const mix=(a,b,t)=>a+(b-a)*t;
export function ramp(a,b,v) {
  const t=clamp((v-a)/(b-a));
  return t*t*(3-2*t);
}
export function nearest(p){
  return stops.reduce((best,s,i)=>Math.abs(s-p)<Math.abs(stops[best]-p)?i:best,0);
}
export function interpolate(keys,p){
  const i=keys.findIndex(k=>k[0]>=p);
  if (i<=0)return keys[i===0?0:keys.length-1].slice(1);
  const from=keys[i-1],to=keys[i],k=ramp(from[0],to[0],p);
  return from.slice(1).map((v,j)=>mix(v,to[j+1],k));
}
export function opacity(i,p) {
  const [start,full,leave,end]=[
    [-1,0,.17,.96],[.97,1.55,2.34,2.87],[3.22,3.77,4.29,4.81],
    [5.21,5.75,6.28,6.78],[7.22,7.65,8.16,8.7],[9.16,9.68,10.28,10.82],
    [10.83,11.32,12,13]
  ][i];
  return ramp(start,full,p)*(1-ramp(leave,end,p));
}

export function cameraPath(w,h,compact,bottom,options){
  const aspect=w/h;
  const {model,integrations,security,decision}=options;
  const product=(i,x,size,tilt,yaw,roll)=>{
    const room=1-bottom[i]-Math.max(.077,46/h);
    const height=Math.min(size,aspect*(i===4&&model==='tablet'?.52:.68));
    return compact
      ? [.5,bottom[i]+room*.54,Math.min(room*.87,aspect*(model==='tablet'&&i===4?.93:1.1)),.5,tilt,yaw,roll]
      : [x,.505,height,.5,tilt,yaw,roll];
  };
  const hero=product(0,.737,.749,-.11,-.41,-.205);
  const unit=model==='tablet'?.67:model==='rugged'?.665:.706;
  const hardware=product(4,.29,unit,-.075,-.37,.13);
  const space=1-bottom[5]-Math.max(.062,45/h);
  const roleSize=compact?Math.min(space*.924,aspect*.958):Math.min(.759,aspect*.725);
  const roles=[compact?.5:.749, compact?bottom[5]+space*.51:.51,
    roleSize,.5,-.026,-.137,-.044];
  function detail(i,x,point,size,turn,tilt){
    const scale=Math.min(size,aspect*.77);
    if(!compact){
      const y=point===0?.169:point>.56?.482:.55;
      return [x,y,scale,point,-.02,turn,tilt];
    }
    const start=bottom[i]+.015;
    const frame=1-start;
    if(point===0)return [.5,start+.04,Math.min(aspect*1.57,frame*1.76),0,-.035,-.07,-.027];
    return [.5,start+frame*.5,Math.min(aspect*1.61,frame*1.57),point,0,0,0];
  }
  const os=detail(1,.73,0,1.24,-.155,-.063);
  const connection=integrations==='dispatch'?detail(2,.282,.465,1.19,.115,.04):detail(2,.282,0,1.21,.105,.044);
  const access=security==='privacy';
  const securityScreen=detail(3,.733,decision==='inbox'&&!access?0:access?.61:.634,1.195,-.104,-.045);
  const pass=(yaw,roll)=>[.5,.54,Math.min(.798,aspect*1.38),.5,-.045,yaw,roll];
  const unlock=compact?pass(-.16,-.048):[.687,.535,.798,.5,-.06,-.21,-.083];
  return [
    [0,...hero],[.055,...hero],[.89,...unlock],[1.83,...os],[2.24,...os],
    [2.99,...pass(.052,.032)],[3.88,...connection],[4.23,...connection],
    [5.02,...pass(-.046,-.034)],[5.91,...securityScreen],[6.25,...securityScreen],
    [6.97,.49,.55,Math.min(.731,aspect*1.06),.5,-.086,-.76,.023],
    [7.71,...hardware],[8.14,...hardware],
    [8.93,...pass(-.12,-.018)],
    [9.79,...roles],[10.25,...roles],
    [11.03,.5,.43,Math.min(.51,aspect*.71),.5,-.06,-.24,.084],
    [11.42,.5,.39,.42,.5,-.04,-.13,.044]
  ];
}
export function contentPath(p,options){
  const {os,integrations,security,decision,model}=options;
  const review=security==='privacy'?'privacy':decision||'draft';
  const selected=integrations==='dispatch'?'answer':integrations;
  const changes=[
    [.42,.67,'home',.22],
    [1.08,1.4,os],[2.35,2.65,'home'],
    [2.61,2.85,'question',.14],[3.08,3.34,'answer'],
    [3.55,3.79,selected],[4.3,4.61,'answer'],
    [4.72,5.08,'draft'],[5.22,5.55,review],
    [6.62,6.97,'lock'],[7.1,7.36,model==='tablet'?'tablet':'lock'],
    [8.47,8.85,'lock'],[8.99,9.46,'roles',.12]
  ];
  let screen='lock';
  for(const [a,b,next,lift] of changes){
    if(p<a)break;
    if(p<b&&screen!==next)return {screen,next,amount:ramp(a,b,p),lift};
    screen=next;
  }
  return {screen};
}
