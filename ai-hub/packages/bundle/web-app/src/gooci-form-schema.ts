import { PlantError } from './gooci-plant-sandbox.ts'

type Field = { key: string; type: 'text'; required: boolean; maxLength: number }
  | { key: string; type: 'integer'; required: boolean; min: number; max: number }

export function requireForm(ok: unknown, status = 400): asserts ok {
  if (!ok) throw new PlantError(status, '表单请求、授权或数据无效')
}

export function object(value: unknown, allowed?: string[]): asserts value is Record<string, unknown> {
  requireForm(value && typeof value === 'object' && !Array.isArray(value)
    && (!allowed || Object.keys(value).every(key => allowed.includes(key))))
}

/** This grammar has no expressions, HTML, callbacks, remote sources or user-provided validation code. */
export function formFields(form: unknown): Field[] {
  object(form, ['kind', 'fields'])
  requireForm(form.kind === 'form-v1' && Array.isArray(form.fields) && form.fields.length >= 1 && form.fields.length <= 16)
  const seen = new Set<string>()
  return form.fields.map((field: unknown): Field => {
    object(field)
    const { key, type, required } = field
    requireForm(typeof key === 'string' && /^[a-z][a-z0-9_]{0,31}$/.test(key) && !seen.has(key)
      && !Object.hasOwn(Object.prototype, key) && typeof required === 'boolean')
    seen.add(key)
    if (type === 'text') {
      object(field, ['key', 'required', 'type', 'maxLength'])
      const { maxLength } = field
      requireForm(typeof maxLength === 'number' && Number.isInteger(maxLength) && maxLength > 0 && maxLength <= 256)
      return { key, required, type, maxLength }
    }
    object(field, ['key', 'required', 'type', 'min', 'max'])
    const { min, max } = field
    requireForm(type === 'integer' && typeof min === 'number' && typeof max === 'number'
      && Number.isSafeInteger(min) && Number.isSafeInteger(max) && min <= max)
    return { key, required, type, min, max }
  })
}

export function answers(fields: Field[], value: unknown) {
  object(value, fields.map(f => f.key))
  const result: Record<string, number | string> = {}
  for (const field of fields) {
    if (!Object.hasOwn(value, field.key) && !field.required) continue
    const v = value[field.key]
    if (field.type === 'integer') {
      requireForm(typeof v === 'number' && Number.isSafeInteger(v) && v >= field.min && v <= field.max)
    } else {
      requireForm(typeof v === 'string' && v.trim() && v.length <= field.maxLength && !/[<>\p{Cc}]/u.test(v))
    }
    result[field.key] = v
  }
  requireForm(Object.keys(result).length)
  return result
}

/** Only the platform template is executable. All displayed data is assigned as text. */
export function formPage(pack: unknown) {
  object(pack, ['name', 'appCode', 'protocol', 'entry', 'hosting', 'ops', 'form'])
  requireForm(pack.ops === undefined || (Array.isArray(pack.ops) && !pack.ops.length))
  formFields(pack.form)
  return `<!doctype html><html lang="zh"><meta charset="utf-8"><title>申请审批</title>
  <main><h1>提交申请</h1><form></form><p role="status"></p><h2>申请记录</h2><section></section></main>
  <script type="module">
  const form=document.querySelector('form'), status=document.querySelector('p'), list=document.querySelector('section');
  async function api(path,body){
    const response=await fetch('/api/'+path,body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:{});
    if(!response.ok) throw Error('请求未确认，请刷新核对或从工作台重新打开');
    return response.json();
  }
  function add(parent,tag,text){const el=document.createElement(tag);el.textContent=text;parent.append(el);return el}
  const report=e=>{status.textContent=e.message};
  async function load(){
    const {fields,rows,review}=await api('form');
    form.replaceChildren(); list.replaceChildren();
    const inputs=fields.map(f=>{
      const label=add(form,'label',f.key), input=add(label,'input','');
      input.required=f.required;
      if(f.type==='integer'){input.type='number';input.min=f.min;input.max=f.max}else input.maxLength=f.maxLength;
      add(form,'br','');return input;
    });
    const submit=add(form,'button','提交'), id=crypto.randomUUID();
    form.onsubmit=async e=>{
      e.preventDefault();submit.disabled=true;
      const values=Object.fromEntries(inputs.flatMap((x,i)=>x.value?[[fields[i].key,x.type==='number'?x.valueAsNumber:x.value]]:[]));
      try{await api('submit',{id,values});status.textContent='已提交';await load()}catch(e){report(e);submit.disabled=false}
    };
    for(const row of rows){
      const p=add(list,'p',row.owner+' '+JSON.stringify(row.values)+' '+row.state);
      if(review && row.state==='pending') for(const action of ['approve','reject']){
        add(p,'button',action==='approve'?'通过':'退回').onclick=()=>api('decision',{id:row.id,revision:row.revision,action}).then(load).catch(report);
      }
    }
  }
  load().catch(report);
  </script></html>`
}
