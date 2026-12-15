import { buildCompanion } from './companions.js';
import * as T from 'three';
import { alphaMark } from './mark.js';

const H=4.20, D=.23;
const PI=Math.PI;
const corners=[[1,1],[-1,1],[-1,-1],[1,-1]];
function shape(width,height,radius,profile,cap=false,steps=24){
  const p=[],uv=[],idx=[],n=(steps+1)*4;
  profile.forEach(([z,inset],layer)=>{
    corners.forEach(([dx,dy],i)=>{
      for(let s=0;s<=steps;s++){
        const a=(i+s/steps)*PI/2;
        const x=dx*(width/2-radius)+(radius-inset)*Math.cos(a);
        const y=dy*(height/2-radius)+(radius-inset)*Math.sin(a);
        p.push(x,y,z);uv.push(x/width+.5,y/height+.5);
      }
    });
    if(layer) for(let j=0;j<n;j++){
      const a=(layer-1)*n+j,b=(layer-1)*n+(j+1)%n;
      idx.push(a,b,a+n, b,b+n,a+n);
    }
  });
  if(cap) {
    const base=p.length/3;
    p.push(0,0,profile.at(-1)[0]);uv.push(.5,.5);
    for(let j=0;j<n;j++) idx.push(base,base-n+j,base-n+(j+1)%n);
  }
  const geo=new T.BufferGeometry();
  geo.setAttribute('position',new T.Float32BufferAttribute(p,3));
  geo.setAttribute('uv',new T.Float32BufferAttribute(uv,2));
  geo.setIndex(idx);geo.computeVertexNormals();
  return geo;
}
const flat=(w,h,r,z)=>shape(w,h,r,[[z,0]],true);
const paint=color=>new T.MeshBasicMaterial({color});
const vertexShader=`
  varying vec3 n, pos, viewP;
  varying vec2 tc;
  void main(){
    n=normalMatrix*normal;
    pos=position;
    tc=uv;
    vec4 mv=modelViewMatrix*vec4(position,1.);
    viewP=mv.xyz;
    gl_Position=projectionMatrix*mv;
  }`;
const lighting=`
  varying vec3 n, pos, viewP;
  varying vec2 tc;
  float band(float t, float mid, float w){
    float d=(t-mid)/w;
    return exp(-d*d);
  }
  float grain(){
    return fract(52.982 * fract(dot(gl_FragCoord.xy,vec2(0.06711,.005838))))-.5;
  }
`;
function alloy(base,shine=1,antenna=false){
  return new T.ShaderMaterial({
    uniforms:{shade:{value:base},shine:{value:shine},antenna:{value:antenna}},
    vertexShader,fragmentShader:lighting+`
    uniform float shade,shine;
    uniform bool antenna;
    void main(){
      vec3 N=normalize(n), V=normalize(-viewP), R=reflect(-V,N);
      float face=max(dot(N,V),0.);
      float h=R.y*.81-R.x*.24+R.z*.54+viewP.y*.25;
      float k=.55+.14*sin(h*7.)+.19*sin(R.z*9.+R.x*3.)+.08*R.y;
      k+=.55*band(h,.36,.105)+.7*band(h,-.79,.052)+.42*band(h,1.1,.26);
      k-=.38*band(h,-.54,.14)+.44*band(h,.05,.066);
      k+=.08*band(h,-.36,.02)+.34*band(h,-1.21,.086);
      k+=.17*pow(1.-face,4.);
      k=mix(.82+.08*R.y,k,shine);
      if(antenna) {
        k+=.24*band(pos.z,.087,.014)-.18*band(pos.z,-.081,.012)+.1*pos.z;
        if((abs(abs(pos.y)-1.54)<.021 && abs(pos.x)>.93) ||
           (abs(abs(pos.x)-.524)<.021 && abs(pos.y)>2.02)) k=.34;
      }
      vec3 c=vec3(.955,.978,1.02)*k*shade;
      c+=vec3(.06,.08,.15)*(1.-smoothstep(-1.8,.45,viewP.y))*(1.-k);
      c+=grain()*.036;
      gl_FragColor=vec4(c,1.);
    }`});
}

function device(model) {
  const tablet=model==='tablet', rugged=model==='rugged';
  const W=tablet ? 3.08 : 2, R=tablet ? .18 : .285;
  const phone=new T.Group();
  const mesh=(geo,mat,x=0,y=0,z=0,parent=phone)=>{
    const part=new T.Mesh(geo,mat);
    part.position.set(x,y,z);parent.add(part);
    return part;
  };
  const metal=alloy(.98,.76,true), titanium=alloy(.99,.71), bevel=alloy(1.03,.91);
  const black=paint(0x030407), graphite=alloy(.22), glass=alloy(.095);
  mesh(shape(W,H,R,[[-D/2,.042],[-.114,.029],[-.109,.017],[-.1,.007],[-.09,.002],[-.08,0],[.08,0],[.09,.002],[.1,.007],[.109,.017],[.114,.029],[D/2,.042]]),metal);
  mesh(shape(W,H,R,[[.107,.014],[.112,.018],[.116,.025],[.117,.032]]),bevel);
  mesh(shape(W,H,R,[[.115,.026],[.12,.03],[.128,.036],[.132,.046],[.132,.086]]),glass);
  mesh(flat(W-.082,4.118,R-.041,.1319),black);
  const screenMat=new T.ShaderMaterial({
    uniforms:{screen:{value:null},nextScreen:{value:null},mixAmount:{value:0},lift:{value:0}},
    vertexShader,fragmentShader:lighting+`
    uniform sampler2D screen, nextScreen;
    uniform float mixAmount, lift;
    void main(){
      vec3 N=normalize(n), V=normalize(-viewP), R=reflect(-V,N);
      vec3 base=texture2D(screen,tc,-.52).rgb;
      if(mixAmount>0.){
        vec2 uv=tc;
        uv.y-=lift*(1.-mixAmount);
        vec3 nextColor=texture2D(nextScreen,uv,-.52).rgb;
        float amount=lift>0.?smoothstep(-.007,.007,uv.y)*mixAmount:mixAmount;
        base=mix(base,nextColor,amount);
      }
      vec3 c=linearToOutputTexel(vec4(base,1.)).rgb;
      float fres=pow(1.-max(0.,dot(N,V)),3.);
      float panel=R.x*.8+R.y*.55;
      float spec=.012+.33*fres+.092*smoothstep(.84,1.4,panel)
        +.05*band(panel,-1.12,.17)+.09*band(panel,.94,.065);
      gl_FragColor=vec4(mix(c,vec3(.84,.89,1.),spec),1.);
    }`
  });
  const face=mesh(flat(W-.134,4.066,R-.063,.1335),screenMat);
  const disk=(parent,x,y,z,r,mat)=>mesh(new T.CircleGeometry(r,64),mat,x,y,z,parent);
  disk(phone,0,1.902,.134,.047,paint(0x222435));
  disk(phone,0,1.902,.135,.042,black);
  disk(phone,0,1.902,.136,.023,paint(0x0c0f1d));
  disk(phone,-.006,1.909,.137,.008,paint(0x242b44));
  mesh(flat(.39,.012,.006,.133),graphite,0,2.047);
  for(const [y,h] of [[.89,.313],[.17,.635]]){
    mesh(flat(.106,h+.025,.053,0),graphite,W/2+.001,y,0).rotation.y=PI/2;
    mesh(shape(.088,h,.044,[[0,0],[.024,0],[.034,.005],[.041,.014],[.041,.018]],true),titanium,W/2+.001,y,0).rotation.y=PI/2;
  }
  mesh(flat(.30,.092,.045,0),graphite,0,-2.101,0).rotation.x=PI/2;
  mesh(flat(.267,.073,.034,0),black,0,-2.102,0).rotation.x=PI/2;
  mesh(flat(.186,.014,.007,0),titanium,0,-2.103,0).rotation.x=PI/2;
  for(let s of [-1,1])for(let i=0;i<6;i++){
    disk(phone,s*(.33+i*.061),-2.102,0,.018,black).rotation.x=PI/2;
  }
  const back=new T.Group();back.rotation.y=PI;phone.add(back);
  const ceramic=new T.ShaderMaterial({
    vertexShader,fragmentShader:lighting+`
    void main(){
      vec3 v=normalize(viewP), r=reflect(v,normalize(n));
      float f=.87+.045*r.z+.053*sin(r.y*6.+r.x*4.+pos.y*.55)-.061*r.x;
      float ao=(length(vec2(max(0.,abs(pos.x)-.53),pos.y-1.28))-.286);
      f-=.35*exp(-max(0.,ao)*30.)+.095*exp(-max(0.,ao)*7.);
      gl_FragColor=vec4(vec3(.961,.976,1.)*f+.027*grain(),1.);
    }`});
  mesh(flat(W-.054,4.146,R-.021,.116),ceramic,0,0,0,back);
  const brand=globalThis.document.createElement('canvas');
  brand.width=brand.height=512;
  const g=brand.getContext('2d');g.scale(2.56,2.56);
  g.fillStyle='#565b68';g.fill(alphaMark);
  const mark=new T.CanvasTexture(brand);mark.colorSpace=T.SRGBColorSpace;
  const logoPlate=mesh(new T.PlaneGeometry(.441,.441),new T.MeshBasicMaterial({map:mark,transparent:true}),0,-.06,.118,back);
  const visor=new T.Group();visor.position.set(tablet?-.48:0,1.28,.115);back.add(visor);
  mesh(shape(1.67,.604,.302,[[0,0],[.015,.008],[.044,.009],[.102,.009],[.118,.014],[.133,.026],[.136,.04],[.136,.047]],true),titanium,0,0,0,visor);
  mesh(flat(1.248,.453,.2265,0),graphite,-.144,0,.137,visor);
  mesh(flat(1.231,.434,.217,0),paint(0x090a0f),-.144,0,.138,visor);
  for(let i=0;i<3;i++){
    const x=-.541+.395*i;
    const lens=(r,z,m)=>disk(visor,x,0,.138+z,r,m);
    lens(.164,.002,graphite);lens(.154,.003,black);lens(.135,.004,alloy(.185));
    lens(.119,.005,paint(0x080a13));lens(.088,.006,paint(0x191c35));
    lens(.076,.007,paint(0x0b0b13));lens(.056,.008,paint(0x04050b));
    disk(visor,x-.042,.045,.147,.022,paint(0x303956));
    disk(visor,x+.03,-.03,.148,.013,paint(0x4d6382));
  }
  disk(visor,.607,.06,.139,.107,alloy(.7));disk(visor,.607,.06,.14,.093,paint(0xfffbf1));
  disk(visor,.607,-.132,.139,.033,graphite);
  const shell=rugged?new T.Group():null;
  if(shell){
    phone.add(shell);
    const bumper=alloy(.23,.32),edge=alloy(.31,.5),blue=paint(0x253aff);
    bumper.side=edge.side=T.DoubleSide;
    const mold=(geometry,material,x=0,y=0,z=0)=>mesh(geometry,material,x,y,z,shell);
    mold(shape(2.22,4.42,.365,[[-.19,.11],[-.19,.037],[-.16,0],[.15,0],[.19,.034],[.19,.103],[.115,.138]]),bumper);
    mold(flat(2.025,4.225,.267,.187),bumper).rotation.y=PI;
    mold(flat(1.944,4.144,.239,.191),edge).rotation.y=PI;
    mold(logoPlate.geometry,logoPlate.material,0,-.06,-.195).rotation.y=PI;
    for(const sx of [-1,1]){
      for(let k=0;k<12;k++){
        const y=-.47-k*.086;
        mold(shape(.286,.038,.019,[[0,0],[.015,.004],[.02,.01]],true,6),edge,sx*1.104,y,0).rotation.y=sx*PI/2;
      }
      const key=mold(shape(.167,sx>0?.56:.339,.067,[[0,0],[.042,.002],[.055,.008],[.06,.014]],true),sx>0?blue:edge,sx*1.11,.625,0);
      key.rotation.y=sx*PI/2;
    }
    for(let i=-6;i<=6;i++)mold(flat(.015,.047,.0075,0),black,i*.046,-2.148,.191);
  }
  function assemble(value){
    if(!shell)return;
    const gap=1-value;
    shell.position.set(-.25*gap*gap,0,-2.5*gap);
  }
  return {phone,face,assemble};
}

export function createScene(mount){
  const renderer=new T.WebGLRenderer({antialias:true,alpha:true,powerPreference:'low-power'});
  renderer.setClearColor(0,0);mount.append(renderer.domElement);
  const scene=new T.Scene(), camera=new T.PerspectiveCamera(23,1,.1,40);
  const models=new Map(), images=new Map();
  camera.position.z=H/(2*Math.tan(23*PI/360));
  camera.updateMatrixWorld();
  const focusPoint=new T.Vector3();
  let width,height,current;
  const rig=new T.Group(), extras=new Map();
  scene.add(rig);
  function companion(kind,amount){
    let item=extras.get(kind);
    if(!item && amount>.001){
      item=buildCompanion(kind,{shape,flat,alloy,paint});
      extras.set(kind,item);rig.add(item);
    }
    if(item)item.visible=amount>.001;
    return item?.visible?item:null;
  }
  function link(start,end){
    const group=new T.Group();
    const path=new T.LineCurve3(start,end);
    const dots=new T.BufferGeometry().setFromPoints(path.getPoints(Math.round(start.distanceTo(end)*10)));
    group.add(new T.Points(dots,new T.PointsMaterial({color:0x515dff,size:.061})));
    const pulse=new T.Mesh(new T.SphereGeometry(.053,16,10),paint(0x0000ff));
    group.add(pulse);rig.add(group);
    return (visible,time)=>{
      group.visible=visible;
      if(visible)pulse.position.lerpVectors(start,end,time);
    };
  }
  let horizontal,vertical;
  function connect(state){
    rig.visible=!!state;
    if(!state)return;
    const {role,devices,weight,time}=state;
    const t=devices.tablet*weight, s=devices.server*weight, c=devices.cloud*weight;
    const tablet=companion('tablet',t);
    if(tablet){
      tablet.userData.setRole(role);
      tablet.rotation.set(-.062,-.205,-.075);
      tablet.scale.setScalar(.61+.39*t);
      tablet.position.set(1.72*t,.11,-.82-1.4*(1-t));
    }
    const server=companion('server',s);
    if(server){
      server.rotation.set(.41,-.345,0);
      server.scale.setScalar(.31+.325*s);
      server.position.set(2.19*s,-.34*s-.59*c,-.63-1.55*(1-s));
    }
    const cloud=companion('cloud',c);
    if(cloud){
      cloud.scale.setScalar(.26+.51*c);
      cloud.position.set(2.19*c,1.04*c+.1,-.63-1.65*(1-c));
    }
    if(!horizontal&&server){
      horizontal=link(new T.Vector3(.97,0,-.32),new T.Vector3(2.13,0,-.32));
      vertical=link(new T.Vector3(2.13,-.37,-.32),new T.Vector3(2.13,.67,-.32));
    }
    const progress=time?time%2450/2450:.38;
    horizontal?.(s>.96&&c>.85,Math.min(1,progress*1.8));
    vertical?.(c>.94,Math.max(0,(progress-.55)/.45));
  }
  function texture(source) {
    if(!images.has(source)){
      const map=new T.CanvasTexture(source);
      map.colorSpace=T.SRGBColorSpace;map.anisotropy=4;
      if(source.dataset.live){
        map.generateMipmaps=false;
        map.minFilter=T.LinearFilter;
      }
      images.set(source,map);
      if(images.size>4){
        const first=images.keys().next().value;
        images.get(first).dispose();
        images.delete(first);
      }
    }
    const texture=images.get(source);
    images.delete(source);images.set(source,texture);
    return texture;
  }
  function resize(w,h) {
    width=w;height=h;camera.aspect=w/h;
    renderer.setPixelRatio(Math.min(2.5,Math.max(1.4,globalThis.devicePixelRatio),2720/w,2370/h));
    renderer.setSize(w,h);
  }
  function update({model,x,y,focus,size,pitch,yaw,roll,screen,next,amount,lift,assembly,companions}) {
    if(!models.has(model))models.set(model,device(model));
    if(current!==models.get(model)){
      if(current)scene.remove(current.phone);
      current=models.get(model);scene.add(current.phone);
    }
    const {phone,face}=current;
    current.assemble(assembly);
    const uniforms=face.material.uniforms;
    uniforms.screen.value=texture(screen);
    uniforms.nextScreen.value=texture(next||screen);
    uniforms.mixAmount.value=amount||0;
    uniforms.lift.value=lift||0;
    phone.rotation.set(pitch,yaw,roll,'ZXY');
    camera.zoom=size;
    camera.updateProjectionMatrix();
    focusPoint.set(0,(.5-focus)*4.066,.1335).applyQuaternion(phone.quaternion).project(camera);
    camera.projectionMatrix.elements[8]=focusPoint.x-(2*x-1);
    camera.projectionMatrix.elements[9]=focusPoint.y-(1-2*y);
    camera.projectionMatrixInverse.copy(camera.projectionMatrix).invert();
    connect(companions);
    renderer.render(scene,camera);
  }
  function project(x,y){
    focusPoint.set((x/390-.5)*1.866,(.5-y/846)*4.066,.1335).applyQuaternion(current.phone.quaternion).project(camera);
    return [(1+focusPoint.x)*width/2,(1-focusPoint.y)*height/2];
  }
  function refresh(canvas){
    const image=images.get(canvas);
    if(image)image.needsUpdate=true;
  }
  return {resize,update,project,refresh,animate:loop=>renderer.setAnimationLoop(loop)};
}
