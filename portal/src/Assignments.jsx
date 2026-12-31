import {useEffect,useState,useRef} from 'react'
import {helpdesk,organization} from './authApi'
import './assignments.css'

function useData(key,read){
  const [state,set]=useState({})
  useEffect(()=>{
    let live=true
    read().then(data=>{if(live)set({key,data})}).catch(()=>{if(live)set({key,error:true})})
    return ()=>{live=false}
  },[key])
  return state.key===key?state:{}
}
function Pending({error}) {
  return error?<p role="alert">Could not load this information. Check access and refresh.</p>:<p>Loading…</p>
}
async function pages(read){
  const items=[]
  for(let page=0;;page++){
    const data=await read({size:50,page})
    items.push(...data.items)
    if(!data.items.length||items.length>=data.total)return items
  }
}
const base=app=>'applications/'+app
const teamsFor=async app=>(await organization('GET',base(app)+'/teams')).filter(t=>t.status==='ACTIVE')
const options=teams=>teams.map(t=><option key={t.id} value={t.id}>{t.name}</option>)
const stamp=value=>new Date(value).toLocaleString()

export function TeamScope({render}) {
  const [selected,set]=useState('')
  const {data,error}=useData('teams',async()=>{
    const [teams,me]=await Promise.all([organization('GET','my-teams'),organization('GET','my-availability')])
    return teams.flatMap(team=>team.applications.flatMap(a=>team.roles.map(role=>({
      team,app:a.id,capacity:me.maxActiveTickets,mine:role==='SUPPORT_AGENT',key:team.id+a.id+role,
      label:team.name+' / '+a.name+' · '+(role==='SUPPORT_AGENT'?'My assignments':'Team queue')
    }))))
  })
  const current=data?.find(t=>t.key===selected)||data?.[0]
  return <div className="directory desk"><p className="eyebrow">Helpdesk</p><h1>My Tickets</h1>
    {!data?<Pending error={error}/>:!current?<p>No active teams with mapped applications.</p>:<>
    <label>Team and application<select value={current.key} onChange={e=>set(e.target.value)}>
      {data.map(x=><option key={x.key} value={x.key}>{x.label}</option>)}</select></label>
    {render(current)}</>}</div>
}

export function Routing({app}) {
  const [rev,reload]=useState(0)
  const [notice,notify]=useState('')
  const [busy,lock]=useState(false)
  const root=base(app)
  const {data,error}=useData(app+rev,()=>Promise.all([teamsFor(app),helpdesk('GET',root+'/routing'),
    pages(q=>helpdesk('GET',root+'/categories',null,q))]))
  if(!data)return <Pending error={error}/>
  const [teams,{settings,mappings},categories]=data
  async function save(e,id){
    e.preventDefault()
    const fields=new FormData(e.currentTarget)
    const teamId=fields.get('team')||null
    lock(true)
    try{
      await helpdesk('PUT',root+(id?'/categories/'+id+'/route':'/routing'),
        id?{teamId}:{defaultTeamId:teamId,automatic:fields.has('automatic')})
      notify('Routing saved. Refresh tickets after the next worker pass.')
      reload(n=>n+1)
    }catch{notify('Could not save routing. Check active mappings.')}
    finally{lock(false)}
  }
  function selector(value,label){
    return <select aria-label={label} name="team" defaultValue={value||''}>
      <option value="">No override</option>
      {value&&!teams.some(t=>t.id===value)&&<option value={value}>Inactive mapping · {value}</option>}
      {options(teams)}</select>
  }
  return <><details className="routing"><summary>Routing settings</summary>
    <fieldset disabled={busy}>
    <form onSubmit={e=>save(e)}>
      <label>Default team{selector(settings.defaultTeamId,'Default team')}</label>
      <label className="automatic"><input type="checkbox" name="automatic" defaultChecked={settings.automatic}/> Automatic assignment</label>
      <button>Save defaults</button>
    </form>
    <h3>Category routes</h3>
    {categories.map(c=><form key={c.id} onSubmit={e=>save(e,c.id)}>
      <label>{c.name}{selector(mappings.find(m=>m.categoryId===c.id)?.teamId,c.name+' team')}</label>
      <button>Save route</button></form>)}
    </fieldset>
  </details>{notice&&<p role="status">{notice}</p>}</>
}

export function Assignment({ticket,app,scope,assign,refresh}){
  const dialog=useRef()
  const [team,set]=useState(ticket.routedTeamId||'')
  const [open,toggle]=useState(false)
  const [busy,lock]=useState(false)
  const [message,fail]=useState('')
  const path=base(app)+'/tickets/'+ticket.id
  const params=scope?{leadTeamId:scope.team.id}:{}
  const {data,error}=useData(path,async()=>{
    if(scope?.mine||ticket.version===undefined)return [[],[]]
    return Promise.all([scope?[scope.team]:assign?teamsFor(app):[],helpdesk('GET',path+'/assignments',null,params)])
  })
  const candidates=useData(team+open,async()=>open&&team?
    helpdesk('GET',path+'/candidates',null,{...params,teamId:team}):[])
  const roster=useData(team,async()=>team&&assign?pages(q=>organization('GET','teams/'+team+'/members',null,q)):[])
  const name=id=>roster.data?.find(m=>m.membershipId===id)?.displayName||id
  const title=ticket.assignedMembershipId?'Reassign':'Assign'
  async function submit(e){
    e.preventDefault()
    const fields=Object.fromEntries(new FormData(e.currentTarget))
    if(!confirm(title+' this ticket to '+name(fields.membershipId)+'?'))return
    lock(true)
    try{
      await helpdesk('POST',path+'/assignments',{...fields,teamId:team,version:ticket.version},params)
      dialog.current.close()
      refresh()
    }catch{fail('Assignment failed. Refresh tickets to check current ownership and capacity.')}
    finally{lock(false)}
  }
  return <div className="ownership">
    <p>Team · {data?.[0].find(t=>t.id===ticket.routedTeamId)?.name||scope?.team.name||ticket.routedTeamId||'Organization queue'}</p>
    {ticket.assignedMembershipId&&<p>Assigned to {scope?.mine?'you':name(ticket.assignedMembershipId)} · {stamp(ticket.assignedAt)}</p>}
    {ticket.reassignmentRequired&&<strong>Reassignment required</strong>}
    {ticket.queueReason&&<p>{ticket.queueReason.replaceAll('_',' ')}</p>}
    {!data?<Pending error={error}/>:!scope?.mine&&<>
      <h3>Assignment history</h3>
      {data[1].map(row=><p key={row.id}>{stamp(row.assignedAt)} · {row.assignmentType} · {name(row.membershipId)}
        {row.releasedAt&&' · Released '+stamp(row.releasedAt)} {row.reason}</p>)}
      {assign&&<button onClick={()=>{toggle(true);fail('');dialog.current.showModal()}}>{title}</button>}
      <dialog ref={dialog} onClose={()=>toggle(false)} aria-label="Choose agent">
        <form onSubmit={submit}>
          <h2>{title} {ticket.reference}</h2>
          <label>Support team<select disabled={!!scope||busy} required value={team} onChange={e=>set(e.target.value)}>
            <option value="">Select team</option>{options(data[0])}</select></label>
          {team&&(!candidates.data?<Pending error={candidates.error}/>:!candidates.data.length?<p>No eligible agents.</p>:
          <label>Agent · active / capacity<select key={team} name="membershipId" required disabled={busy}>
            <option value="">Select agent</option>
            {candidates.data.map(a=><option key={a.membershipId} value={a.membershipId}
              disabled={a.activeCount>=a.maxActiveTickets||(a.membershipId===ticket.assignedMembershipId&&team===ticket.routedTeamId)}>
              {name(a.membershipId)} · {a.activeCount} / {a.maxActiveTickets}</option>)}</select></label>)}
          <label>Reason<textarea name="reason" maxLength={500}/></label>
          {message&&<p role="alert">{message}</p>}
          <button disabled={busy||!team||!candidates.data?.length}>Confirm {title.toLowerCase()}</button>
          <button type="button" disabled={busy} onClick={()=>dialog.current.close()}>Cancel</button>
        </form>
      </dialog>
    </>}
  </div>
}
