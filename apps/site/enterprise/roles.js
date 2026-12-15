export const roles={
  site:{
    label:'Site lead',
    icon:'M3 16v-1a9 9 0 0 1 6-8.5M15 6.5a9 9 0 0 1 6 8.5v1M9 11V5h6v6M2 16h20v3H2Z',
    lead:'A doorway shifts on the plans.',
    story:'Jo opens the new floor plan on her tablet. Her phone shows the same room and its walkthrough checklist.',
    layout:['graphic','apps','detail'],equipment:'tablet',
    shortcuts:[14,8,10,13,1,12,6,0],
  },
  courier:{
    label:'Courier',
    icon:'M2 6h12v11H8m-4 0H2V6m12 3h4l4 5v3h-2m-4 0h-2M6 15a2 2 0 1 1 0 4 2 2 0 1 1 0-4Zm12 0a2 2 0 1 1 0 4 2 2 0 1 1 0-4Z',
    lead:'A delivery window moves up.',
    story:'Alpha reroutes Maya to Harbor Center. The new stop moves to her home screen, with the gate code just below the map.',
    layout:['graphic','detail','apps'],
    shortcuts:[12,1,0,10,6,8,2,3],
  },
  retail:{
    label:'Store associate',
    icon:'M4 7h16l1 14H3L4 7Zm4 3V6a4 4 0 1 1 8 0v4',
    lead:'The last blue bag is on hold.',
    story:'Leo scans the tag. His phone shows nearby stock and sends a pickup request to the other store’s tablet.',
    layout:['detail','graphic','apps'],equipment:'tablet',
    shortcuts:[10,1,14,0,8,2,12,4],
  },
  producer:{
    label:'Producer',
    icon:'M2 10v4m4-8v12m4-15v18m4-13v8m4-11v14m4-9v4',
    lead:'The perfect take happens early.',
    story:'Sam marks the moment on the waveform. Alpha keeps the clip and its timecode together, one tap from the edit notes.',
    layout:['apps','graphic','detail'],
    shortcuts:[10,13,11,14,4,1,6,7],
  },
  picker:{
    label:'Stock picker',
    icon:'M3 7l9-5 9 5v10l-9 5-9-5V7Zm0 0 9 5 9-5m-9 5v10M7.5 4.5l9 5V14',
    lead:'A rush order comes in.',
    story:'The warehouse server updates Ana’s pick list. Her phone puts the next bin up top and brings the scanner within reach.',
    layout:['detail','apps','graphic'],equipment:'server',
    shortcuts:[8,10,1,12,14,7,0,4],
  },
  admin:{
    label:'IT admin',
    icon:'M4 3h16a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1Zm0 11h16a1 1 0 0 1 1 1v5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-5a1 1 0 0 1 1-1ZM7 6.5h1m-1 11h1',
    lead:'An update goes out to 250 phones.',
    story:'Eli tracks the rollout on his phone. Device logs stay on the local server. Only the totals go to the cloud.',
    layout:['graphic','detail','apps'],equipment:'hybrid',
    shortcuts:[16,17,1,2,14,6,9,4],
  },
};

export function setupRoles(onChange){
  const choices=globalThis.document.querySelector('#role-options');
  const copy=globalThis.document.querySelector('#role-copy');
  const keys=Object.keys(roles);
  let current;
  function select(key){
    if(key===current)return;
    const previous=current;
    current=key;
    for(const button of choices.children)button.setAttribute('aria-pressed',String(button.dataset.role===key));
    const {lead,story}=roles[key];
    const title=globalThis.document.createElement('strong');
    title.textContent=lead;
    copy.replaceChildren(title,' '+story);
    if(previous)onChange(key);
  }
  for(const key of keys){
    const {label,icon}=roles[key];
    const button=globalThis.document.createElement('button');
    button.dataset.role=key;
    button.innerHTML='<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path d="'+icon+'"/></svg>';
    button.append(label);
    button.addEventListener('pointerenter',e=>{
      if(e.pointerType==='mouse' || e.pointerType==='pen')select(key);
    });
    button.onfocus=button.onclick=()=>select(key);
    button.onkeydown=e=>{
      const dir={ArrowRight:1,ArrowLeft:-1}[e.key];
      if(dir){
        e.preventDefault();
        choices.children[(keys.indexOf(key)+dir+keys.length)%keys.length].focus({preventScroll:true});
      }
    };
    choices.append(button);
  }
  select(keys[0]);
  return current;
}
