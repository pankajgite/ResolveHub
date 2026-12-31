import {useEffect,useRef,useState} from 'react'
import axios from 'axios'
import {organization,helpdesk} from './authApi'
import './desk.css'
import {Routing,Assignment,TeamScope} from './Assignments'

const priority=['LOW','MEDIUM','HIGH','CRITICAL']
const statuses=['OPEN','ASSIGNED','IN_PROGRESS','WAITING_FOR_CUSTOMER','RESOLVED','REOPENED','CLOSED']
const choices=list=>list.map(x=><option key={x}>{x}</option>)
const when=date=>new Date(date).toLocaleString()
const formData=e=>Object.fromEntries(new FormData(e.currentTarget))

function useOptions(get) {
  const [rows,set]=useState(null)
  useEffect(()=>{
    let live=true
    async function load(){
      const all=[]
      for(let page=0;live;page++){
        const result=await get({page,size:50,status:'ACTIVE',search:''})
        all.push(...result.items)
        if(!result.items.length || all.length>=result.total)break
      }
      if(live)set(all)
    }
    load().catch(()=>{if(live)set(false)})
    return ()=>{live=false}
  },[get])
  return rows
}
const applications=q=>organization('GET','applications',null,q)
export function TeamTickets(){
  return <TeamScope render={scope=><Directory key={scope.team.id+scope.app+scope.mine} app={scope.app} scope={scope} assign={!scope.mine}/>}/>
}

export default function Desk({categories,manage,route,assign}) {
  const apps=useOptions(applications)
  const [selected,set]=useState('')
  const app=selected || apps?.[0]?.id
  return <div className="directory desk">
    <p className="eyebrow">Helpdesk</p><h1>{categories?'Categories':'Tickets'}</h1>
    {apps===false?<p role="alert">Cannot load applications.</p>:!apps?<p>Loading…</p>:!apps.length?<p>No active applications.</p>:
      <><label>Application<select value={app} onChange={e=>set(e.target.value)}>
        {apps.map(a=><option key={a.id} value={a.id}>{a.name}</option>)}</select></label>
      {route&&<Routing key={'routing'+app} app={app}/>}
      <Directory key={app} app={app} categories={categories} manage={manage} assign={assign}/></>}
  </div>
}

function Directory({app,categories,manage,post,revision,scope,assign}) {
  const [q,set]=useState({page:0,size:10,search:''})
  const [data,show]=useState()
  const [item,select]=useState()
  const [error,fail]=useState('')
  const [busy,lock]=useState(false)
  const scoped=scope?'?teamId='+scope.team.id+'&mine='+scope.mine:''
  const path='applications/'+app+(categories?'/categories':scope||assign?'/work':'/tickets')
  useEffect(()=>{
    let live=true
    show(null)
    fail('')
    const load=post?post('tickets/search',q):helpdesk('GET',path+scoped,null,q)
    load.then(x=>{if(live)show(x)}).catch(()=>{if(live)fail('Could not load records. Check your session.')})
    return ()=>{live=false}
  },[q,post,path,revision,scoped])
  function change(fields){select(null);set({...q,page:0,...fields})}
  async function act(work,write=false) {
    lock(true);fail('')
    try {
      const result=await work()
      if(write)change({})
      else select(result)
    } catch(e){fail(e.response?.status===409?'That slug is already in use.':'Request failed. Check your access and try again.')}
    finally{lock(false)}
  }
  function save(e){
    e.preventDefault()
    const input=formData(e)
    act(()=>item.id?helpdesk('PATCH',path+'/'+item.id,input):helpdesk('POST',path,input),true)
  }
  function toggle(x){
    const status=x.status==='ACTIVE'?'INACTIVE':'ACTIVE'
    if(confirm('Set '+x.name+' to '+status+'?'))act(()=>helpdesk('PATCH',path+'/'+x.id+'/status',{status}),true)
  }
  return <section>
    <fieldset disabled={busy}>
      {scope?.mine&&data&&<p>Active across this organization · {data.activeCount} / {scope.capacity??'Not configured'}</p>}
      {(assign||scope)&&<div className="pager">
        {assign&&<button onClick={()=>change({queue:!q.queue})}>{q.queue?'All tickets':'Pending queue'}</button>}
        <button onClick={()=>change({page:q.page})}>Refresh tickets</button></div>}
      <div className="filters">
        <input type="search" aria-label="Search" placeholder={categories?'Name or slug':'Reference or title'} value={q.search} onChange={e=>change({search:e.target.value})}/>
        <select aria-label="Status" value={q.status||''} onChange={e=>change({status:e.target.value||undefined})}><option value="">All statuses</option>{choices(categories?['ACTIVE','INACTIVE']:statuses)}</select>
        {!categories&&<select aria-label="Priority" value={q.priority||''} onChange={e=>change({priority:e.target.value||undefined})}><option value="">All priorities</option>{choices(priority)}</select>}
        {manage&&<button className="primary" onClick={()=>select({})}>Create category</button>}
      </div>
      {error&&<p role="alert">{error}</p>}
      {categories&&manage&&item&&<form key={item.id||'new'} onSubmit={save}>
        <label>Category name<input required name="name" maxLength={120} defaultValue={item.name}/></label>
        {!item.id&&<label>Slug<input required name="slug" maxLength={80} pattern="[a-z0-9]+(-[a-z0-9]+)*"/></label>}
        <label>Description<textarea name="description" maxLength={1000} defaultValue={item.description}/></label>
        <button className="primary">Save category</button> <button type="button" onClick={()=>select(null)}>Cancel</button>
      </form>}
      {!categories&&item&&<article>
        <button onClick={()=>select(null)}>Close details</button>
        <h2>{item.reference} · {item.title}</h2>
        <p>{item.category} · {item.priority} · {item.status}{item.status==='OPEN'?' · Unassigned':''}</p>
        {!post&&<Assignment key={item.id} ticket={item} app={app} scope={scope} assign={assign} refresh={()=>change({page:q.page})}/>}
        <p style={{whiteSpace:'pre-wrap'}}>{item.description}</p>
        <h3>Status history</h3>
        {item.history.map((h,i)=><p key={i}>{when(h.occurredAt)} · {h.newStatus}</p>)}
      </article>}
      {!data?!error&&<p>Loading…</p>:!data.items.length?<p>No results.</p>:<div className="desk-scroll">
        <table><thead><tr>{(categories?['Name','Slug','Status','Actions']:['Reference','Title','Category','Priority','Status','Created']).map(label=><th key={label}>{label}</th>)}</tr></thead>
        <tbody>{data.items.map(x=><tr key={x.id}>{categories?
          <><td>{x.name}</td><td>{x.slug}</td><td>{x.status}</td><td>{manage&&<>
            <button onClick={()=>select(x)}>Edit</button> <button onClick={()=>toggle(x)}>{x.status==='ACTIVE'?'Deactivate':'Activate'}</button></>}</td></>:
          <><td><button onClick={()=>act(()=>post?post('tickets/'+x.id+'/view',{}):helpdesk('GET',path+'/'+x.id+scoped))}>{x.reference}</button>
            {!post&&<div className="route-info">{x.reassignmentRequired&&<strong>Reassignment required</strong>}
              {x.routedTeamId&&<div>Team · {scope?.team.name||x.routedTeamId}</div>}{x.queueReason?.replaceAll('_',' ')}</div>}</td>
          <td data-label="Title">{x.title}</td><td data-label="Category">{x.category}</td><td data-label="Priority">{x.priority}</td><td data-label="Status">{x.status}</td><td data-label="Created">{when(x.createdAt)}</td></>}</tr>)}</tbody></table>
      </div>}
      <div className="pager"><button disabled={!q.page} onClick={()=>change({page:q.page-1})}>Previous</button>
        Page {q.page+1}<button disabled={!data||(q.page+1)*q.size>=data.total} onClick={()=>change({page:q.page+1})}>Next</button></div>
    </fieldset>
  </section>
}

export function CustomerDesk({token}) {
  const [post]=useState(()=>async(path,body,key)=>{
    const headers={Authorization:'Bearer '+token}
    if(key)headers['Idempotency-Key']=key
    return (await axios.post('/api/v1/helpdesk/customer/'+path,body,{headers,timeout:20000})).data
  })
  const [load]=useState(()=>q=>post('categories',q))
  const categories=useOptions(load)
  const [notice,set]=useState('')
  const [version,bump]=useState(0)
  const [busy,lock]=useState(false)
  const attempt=useRef(null)
  async function submit(e) {
    e.preventDefault()
    const form=e.currentTarget
    const body=formData(e)
    const signature=JSON.stringify(body)
    const retry=attempt.current?.signature===signature
    if(busy||!confirm(retry?'Retry this same submission?':'Submit this ticket?'))return
    if(!retry)attempt.current={signature,key:crypto.randomUUID()}
    lock(true)
    try{
      const ticket=await post('tickets',body,attempt.current.key)
      attempt.current=null
      form.reset()
      set('Created '+ticket.reference)
      bump(v=>v+1)
    }catch(e){
      set(e.response?.status===409?'Category inactive or submission conflict. Check your tickets.':'Submission unconfirmed. Check your tickets before retrying.')
    }finally{lock(false)}
  }
  return <div className="directory desk"><h2>My tickets</h2>
    {categories===false?<p role="alert">Could not load categories.</p>:!categories?<p>Loading…</p>:!categories.length?<p>No active categories.</p>:
      <form onSubmit={submit}><fieldset disabled={busy}>
        <label>Ticket category<select required name="categoryId"><option value="">Select a category</option>
          {categories.map(c=><option key={c.id} value={c.id}>{c.name}</option>)}</select></label>
        <label>Ticket title<input required name="title" maxLength={200}/></label>
        <label>Ticket description<textarea required name="description" maxLength={8000}/></label>
        <label>Ticket priority<select name="priority" defaultValue="MEDIUM">{choices(priority)}</select></label>
        <button className="primary">Submit ticket</button>
      </fieldset></form>}
    {notice&&<p role="status">{notice}</p>}
    <Directory post={post} revision={version}/>
  </div>
}
