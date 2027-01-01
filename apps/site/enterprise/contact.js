export function setupContact(currentFocus){
  const dialog=globalThis.document.querySelector('#contact'), data=globalThis.document.querySelector('#data');
  const form=dialog.querySelector('form'), status=globalThis.document.querySelector('#confirmation');
  const submit=form.querySelector('[type="submit"]'), note=globalThis.document.querySelector('#delivery');
  const offline=globalThis.location.protocol==='file:';
  for (const modal of [dialog,data]){
    modal.querySelector('.close').onclick=()=>modal.close();
    modal.onclick=e=>{
      if(e.target!==modal)return;
      const b=modal.getBoundingClientRect();
      if(e.clientX<b.left||e.clientX>b.right||e.clientY<b.top||e.clientY>b.bottom)modal.close();
    };
  }
  globalThis.document.querySelector('#data-info').onclick=()=>data.showModal();
  let custom=false;
  form.elements.focus.onchange=()=>{custom=true};
  const label=submit.querySelector('span');
  if(offline){
    label.textContent='Open email draft';
    note.textContent='In this offline copy, the form opens in your email app.';
  }else{
    note.textContent='This form sends an email to the Alpha team.';
  }
  const initial=label.textContent;
  const invite=()=>{
    data.close();
    if(!custom)form.elements.focus.value=currentFocus();
    form.hidden=false;
    status.textContent='';
    status.className='';
    dialog.showModal();
  };
  globalThis.document.querySelectorAll('.contact').forEach(button=>button.onclick=invite);
  if(globalThis.location.hash==='#contact')invite();
  form.onsubmit=async e=>{
    e.preventDefault();
    if(submit.disabled)return;
    const values=Object.fromEntries(new globalThis.FormData(form));
    const {company,email,job,focus,count}=values;
    if(!company.trim()||!job.trim()){
      status.textContent='Please add your company and a short project description.';
      status.className='error';
      return;
    }
    if(offline){
      const lines=['Hello Alpha team,','',job,'',company,email,focus,count].join('\r\n');
      globalThis.location.href=dialog.querySelector('.destination a').href+'&body='+encodeURIComponent(lines);
      return;
    }
    submit.disabled=true;
    label.textContent='Submitting…';
    status.textContent='';
    status.className='';
    try{
      const response=await globalThis.fetch(form.action,{
        method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify(values),signal:globalThis.AbortSignal.timeout(15000)
      });
      const result=await response.json();
      if(!response.ok||result.ok!==true)throw Error('Unable to submit');
      form.hidden=true;
      form.reset();
      custom=false;
      status.textContent='Thanks for your inquiry. Our team will reply to '+email+'.';
    }catch{
      status.textContent=dialog.querySelector('.destination a')
        ? 'We couldn’t confirm your inquiry. Try again or use the email address above.'
        : 'We couldn’t confirm your inquiry. Please try again in a moment.';
      status.className='error';
    }finally{
      submit.disabled=false;
      label.textContent=initial;
    }
  };
}
