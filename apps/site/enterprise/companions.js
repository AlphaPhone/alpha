import * as T from 'three';
import { alphaMark } from './mark.js';
import { wallpaper } from './silk.js';

const mark = alphaMark;
const halfTurn = Math.PI / 2;

function canvasMaterial(width, height, draw) {
  const canvas = globalThis.document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  draw(canvas.getContext('2d'));
  const map = new T.CanvasTexture(canvas);
  map.colorSpace = T.SRGBColorSpace;
  map.anisotropy = 4;
  return new T.MeshBasicMaterial({ map });
}

function add(group, geometry, material, x = 0, y = 0, z = 0) {
  const mesh = new T.Mesh(geometry, material);
  mesh.position.set(x, y, z);
  group.add(mesh);
  return mesh;
}

function server(group, { shape, flat, alloy, paint }) {
  const dark = paint(0x0c0f19);
  const horizontal = (geometry, material) => add(group, geometry.rotateX(-halfTurn), material);
  horizontal(shape(2.37, 1.78, .27, [[-.43,.025],[-.406,0],[-.32,0]]), alloy(.16,.22));
  horizontal(shape(2.6, 2, .36, [
    [-.345,.047],[-.342,.028],[-.334,.013],[-.311,0],[.34,0],
    [.356,.003],[.37,.016],[.377,.03],[.378,.035]
  ]), alloy(.98,.31));
  horizontal(shape(2.55, 1.95, .335, [[.373,0],[.389,0]]), alloy(.32,.44));
  horizontal(shape(2.6, 2, .36, [[.388,.023],[.394,.01],[.405,.01],[.417,.023],[.42,.036]]), alloy(1.04,.67));
  const lid = canvasMaterial(1040, 800, ctx => {
    const finish = ctx.createLinearGradient(300, 0, 800, 800);
    finish.addColorStop(0, '#f0f2f7');
    finish.addColorStop(.55, '#d0d5df');
    finish.addColorStop(1, '#b0b8c8');
    ctx.fillStyle = finish;
    ctx.fillRect(0, 0, 1040, 800);
    ctx.fillStyle = '#424957';
    ctx.translate(388, 268);
    ctx.scale(1.32, 1.32);
    ctx.fill(mark);
  });
  horizontal(flat(2.53,1.93,.325,.42), lid);
  for (const x of [-.79, -.43]) {
    add(group, flat(.255,.108,.054,0), alloy(.5,.58), x, .015, 1.002);
    add(group, flat(.226,.079,.039,0), dark, x, .015, 1.004);
    add(group, flat(.151,.016,.008,0), paint(0x8790a2), x, .015, 1.006);
  }
  for (const [x, color] of [[.655,0x153aff],[.805,0xffffff]]) {
    add(group, new T.CircleGeometry(.047,24), alloy(.36), x, .015, 1.002);
    add(group, new T.CircleGeometry(.032,24), paint(color), x, .015, 1.004);
  }
  const vents = new T.InstancedMesh(flat(.044,.383,.022,0).rotateY(halfTurn), dark, 17);
  const pose = new T.Matrix4();
  for (let i=0; i<vents.count; i++) vents.setMatrixAt(i,pose.makeTranslation(1.302,.015,(i-8)*.07));
  group.add(vents);
}

function floorPlan(ctx) {
  const ink = ctx.createLinearGradient(100, 300, 520, 644);
  ink.addColorStop(0, '#3159ff');
  ink.addColorStop(1, '#0018bd');
  ctx.fillStyle = ink;
  ctx.fillRect(70,300,460,376);
  const line = (d, width, color) => {
    ctx.strokeStyle = color;
    ctx.lineWidth = width;
    ctx.stroke(new globalThis.Path2D(d));
  };
  for (let i=0; i<15; i++) {
    line(`M${80+32*i} 300v390 M70 ${306+32*i}h460`, 1, '#c4deff40');
  }
  ctx.translate(50, 255);
  ctx.scale(1.44, 1.44);
  line('M31 72H316V251H31ZM31 161h77v90M108 161h52m48 0h108M232 72v89M91 72v45H31', 6, '#fff');
  line('M160 161v-48a48 48 0 0 1 48 48', 4, '#ffee55');
  line('M160 161h48', 7, '#ffee55');
  for (const [r, color] of [[26,'#ffff662b'], [7,'#ffee55']]) {
    ctx.fillStyle = color;
    ctx.beginPath();
    ctx.arc(184,161,r,0,Math.PI*2);
    ctx.fill();
  }
}

function cobaltTote(ctx) {
  const ground = ctx.createRadialGradient(337,434,20,337,452,306);
  ground.addColorStop(0, '#fff');
  ground.addColorStop(1, '#dce4f6');
  ctx.fillStyle = ground;
  ctx.fillRect(70,300,460,376);
  ctx.save();
  ctx.translate(329,476);
  ctx.shadowColor = '#15206852';
  ctx.shadowBlur = 31;
  ctx.shadowOffsetY = 20;
  ctx.strokeStyle = '#0018c6';
  ctx.lineWidth = 20;
  ctx.stroke(new globalThis.Path2D('M-58 -13 V-64 A58 58 0 0 1 58 -64 V-13'));
  const fabric = ctx.createLinearGradient(-114,0,110,30);
  for (const [p,c] of [[0,'#04169e'],[.16,'#163dff'],[.75,'#0124ed'],[.92,'#163cff'],[1,'#001fca']]) {
    fabric.addColorStop(p,c);
  }
  ctx.fillStyle = fabric;
  ctx.fill(new globalThis.Path2D('M-106 -37 Q0 -30 106 -37 L124 129 Q125 141 112 141 H-112 Q-125 141 -124 129Z'));
  ctx.shadowColor = 'transparent';
  ctx.strokeStyle = '#96bbff7a';
  ctx.lineWidth = 4;
  ctx.stroke(new globalThis.Path2D('M-58 -33V128 M58 -33V128'));
  ctx.lineWidth = 2;
  ctx.setLineDash([4,3]);
  ctx.stroke(new globalThis.Path2D('M-106 -23 Q0 -16 106 -23 M-111 131H111'));
  ctx.restore();
}

function tabletCard(ctx, role) {
  const plan = role === 'site';
  ctx.save();
  ctx.fillStyle = '#fcfdff';
  ctx.beginPath();
  ctx.roundRect(45,142,510,560,43);
  ctx.fill();
  ctx.textAlign = 'center';
  ctx.font = '600 33px Public, sans-serif';
  ctx.fillStyle = '#0000ff';
  ctx.fillText(plan ? 'Revised plan' : 'North store', 326,201);
  ctx.fillStyle = '#0b0c10';
  ctx.font = plan ? '620 67px Public, sans-serif' : '620 51px Public, sans-serif';
  ctx.letterSpacing = '-2px';
  ctx.fillText(plan ? 'Room 204' : 'Pickup request', 326,266);
  ctx.beginPath();
  ctx.roundRect(70,300,460,376,26);
  ctx.clip();
  if (plan) floorPlan(ctx);
  else cobaltTote(ctx);
  ctx.restore();
}

function tablet(group, { shape, flat, alloy, paint }) {
  const frame = alloy(.98,.75);
  add(group, shape(2.7,3.7,.186,[
    [-.096,.032],[-.094,.019],[-.087,.009],[-.072,0],[.058,0],
    [.073,.004],[.082,.014],[.086,.025],[.086,.044]
  ]), frame);
  add(group, flat(2.65,3.65,.161,.087), paint(0x070810));
  const glass = canvasMaterial(1200, 1680, ctx => {
    ctx.scale(2, 2);
    ctx.save();
    ctx.scale(600/390, 840/846);
    wallpaper(ctx);
    ctx.restore();
    ctx.fillStyle = 'white';
    ctx.save();
    ctx.translate(274, 53);
    ctx.scale(.26, .26);
    ctx.fill(mark);
    ctx.restore();
    ctx.beginPath();
    ctx.roundRect(209, 820, 182, 5, 2.5);
    ctx.fill();
    const softbox = ctx.createLinearGradient(0, 0, 600, 620);
    softbox.addColorStop(0, '#f5f8ff2e');
    softbox.addColorStop(.4, '#e4f5ff04');
    softbox.addColorStop(.89, '#cdfaff00');
    softbox.addColorStop(1, '#bcd5ff14');
    ctx.fillStyle = softbox;
    ctx.fillRect(0, 0, 600, 840);
  });
  const ctx = glass.map.image.getContext('2d');
  let currentRole;
  group.userData.setRole = role => {
    if (currentRole === role || (role !== 'site' && role !== 'retail')) return;
    currentRole = role;
    tabletCard(ctx, role);
    glass.map.needsUpdate = true;
  };
  group.userData.setRole('site');
  add(group, flat(2.48,3.48,.104,.088), glass);
  add(group, new T.CircleGeometry(.025,24), paint(0x1f2539), 0, 1.782, .089);
  for (const y of [1.02,1.35]) {
    const button = shape(.086,.267,.043,[[0,0],[.021,.002],[.032,.011]], true);
    add(group, button.rotateY(halfTurn), frame, 1.349, y, 0);
  }
}

function cloudGeometry() {
  const geometry = new T.SphereGeometry(1, 88, 52);
  const merge = (a,b) => Math.min(a,b) - Math.max(0,.087-Math.abs(a-b))**2 / .348;
  function field(x,y,z) {
    const side = Math.max(0, Math.abs(x) - .665);
    const z2 = z*z*1.28;
    const base = Math.sqrt(side*side + (y+.27)**2 + z2) - .385;
    const left = Math.sqrt((x+.46)**2 + (y-.025)**2 + z2) - .337;
    const top = Math.sqrt((x-.14)**2 + (y-.132)**2 + z2) - .54;
    return merge(merge(base, left), top);
  }
  const { position, normal } = geometry.attributes;
  const v = new T.Vector3(), n = new T.Vector3();
  for (let i=0; i<position.count; i++) {
    v.fromBufferAttribute(position,i);
    let lo=0, hi=1.25;
    for (let j=0; j<13; j++) {
      const r=(lo+hi)/2;
      if (field(v.x*r,v.y*r,v.z*r) > 0) hi=r;
      else lo=r;
    }
    const {x,y,z} = v.multiplyScalar((lo+hi)/2);
    position.setXYZ(i,x,y,z);
    const d=.002;
    n.set(field(x+d,y,z)-field(x-d,y,z), field(x,y+d,z)-field(x,y-d,z), field(x,y,z+d)-field(x,y,z-d)).normalize();
    normal.setXYZ(i,n.x,n.y,n.z);
  }
  return geometry;
}

function cloud(group) {
  const glaze = new T.ShaderMaterial({
    vertexShader: `
      varying vec3 n, eye;
      varying float high;
      void main() {
        vec4 mv = modelViewMatrix * vec4(position,1.);
        eye = -mv.xyz;
        n = normalMatrix * normal;
        high = position.y;
        gl_Position = projectionMatrix * mv;
      }`,
    fragmentShader: `
      varying vec3 n, eye;
      varying float high;
      void main() {
        vec3 N = normalize(n), V = normalize(eye);
        vec3 R = reflect(-V,N);
        float facing = max(dot(N,V),0.);
        float light = .54 * high + dot(N,vec3(-.28,.55,.22));
        vec3 color = mix(vec3(.075,.105,.87),vec3(.26,.56,1.),smoothstep(-.65,.48,light));
        color = mix(color,vec3(.78,.955,1.),smoothstep(.33,1.,light));
        float edge = 1. - facing;
        color += vec3(.08,.16,.34) * smoothstep(.44,.92,edge);
        color += vec3(.34,.54,.66) * pow(edge,5.);
        vec3 studio = normalize(vec3(-.42,.84,.15));
        float spec = max(dot(R,studio),0.);
        color += vec3(.47,.47,.46) * pow(spec,24.);
        float glow = max(dot(R,normalize(vec3(.54,-.78,.42))),0.);
        color += vec3(.21,.28,.16) * pow(glow,9.);
        gl_FragColor = vec4(color,1.);
      }`
  });
  add(group, cloudGeometry(), glaze);
}

export function buildCompanion(kind, helpers) {
  const group = new T.Group();
  group.name = kind;
  if (kind === 'server') server(group, helpers);
  else if (kind === 'tablet') tablet(group, helpers);
  else if (kind === 'cloud') cloud(group);
  else throw new Error('Unknown companion ' + kind);
  return group;
}
