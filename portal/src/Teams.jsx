import { useState, useEffect } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { organization } from './authApi'
import { Field, ErrorMessage, Loading } from './components'
import './teams.css'

const base = '/dashboard/teams'
const roles = ['TEAM_LEAD','SUPPORT_AGENT']
function explain(e) {
  return ({
    400:'Check the fields, role selection or capacity limit.',
    403:'You no longer have permission for this action.',
    404:'This item is unavailable.',
    409:'Check for a duplicate slug, inactive record or missing capacity.',
  })[e.response?.status] || 'Could not complete this request. Please try again.'
}

function useRead(path, params={}, revision=0) {
  const key = JSON.stringify([path,params,revision])
  const [state,set] = useState({})
  useEffect(()=>{
    let live = true
    const [url,query] = JSON.parse(key)
    const timer = setTimeout(()=>{
      organization('GET',url,undefined,query)
        .then(data=>{ if(live) set({key,data}) })
        .catch(e=>{ if(live) set({key,error:explain(e)}) })
    },query.search ? 240 : 0)
    return ()=>{live=false;clearTimeout(timer)}
  },[key])
  if (key!==state.key) return [null,<Loading>Loading…</Loading>]
  return [state.data,state.error && <ErrorMessage message={state.error}/>]
}

function useWrite() {
  const [busy,lock] = useState(false)
  const [error,fail] = useState('')
  const [rev,set] = useState(0)
  async function write(method,path,body,after) {
    if (busy) return
    lock(true)
    fail('')
    try {
      const data = await organization(method,path,body)
      set(v=>v+1)
      after?.(data)
    } catch (e) { fail(explain(e)) }
    finally { lock(false) }
  }
  return {write,busy,rev,error:<ErrorMessage message={error}/>}
}

function Pager({page, change, total}) {
  return <div className="pager">
    <button type="button" disabled={!page} onClick={()=>change(page-1)}>Previous</button>
    <span>Page {page+1} · {total} total</span>
    <button type="button" disabled={(page+1)*10>=total} onClick={()=>change(page+1)}>Next</button>
  </div>
}

export function Capacity({member,editable,refresh}) {
  const {write,busy,error} = useWrite()
  const path = 'staff/'+member.membershipId
  return <div className="capacity">
    <strong>{member.available?'Available':'Unavailable'}</strong>
    <small>Maximum {member.maxActiveTickets ?? 'not set'}</small>
    {editable && <details><summary>Configure</summary>
      <form onSubmit={e=>{
        e.preventDefault()
        const value=e.currentTarget.elements.capacity.value
        write('PATCH',path+'/capacity',{maxActiveTickets:value===''?null:Number(value)},refresh)
      }}>
        <label>Maximum active tickets<input name="capacity" type="number" min="0" step="1" defaultValue={member.maxActiveTickets ?? ''}/></label>
        <button disabled={busy}>Save capacity</button>
      </form>
      <button disabled={busy || !member.maxActiveTickets} onClick={()=>
        write('PATCH',path+'/availability',{available:!member.available},refresh)}>
        {member.available?'Set unavailable':'Set available'}
      </button>
      {error}
    </details>}
  </div>
}

function RoleFields({current=[]}) {
  return <div className="role-fields">{roles.map(role=>
    <label key={role}><input type="checkbox" name="roles" value={role} defaultChecked={current.includes(role)}/>
      {role==='TEAM_LEAD'?'Team lead':'Support agent'}</label>)}</div>
}

function Pick({type,submit}) {
  const staff = type==='staff'
  const [search,query] = useState('')
  const [page,change] = useState(0)
  const [rows,feedback] = useRead(type,{search,status:'ACTIVE',page,size:10})
  const [error,fail] = useState('')
  return <form className="pick" onSubmit={e=>{
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const selected = form.getAll('roles')
    if (staff && !selected.length) return fail('Select at least one role.')
    fail('')
    if (!staff || confirm('Assign or replace this member’s complete team role set?'))
      submit(form.get('target'),selected)
  }}>
    <h3>{staff?'Assign existing staff':'Map an application'}</h3>
    <input type="search" aria-label="Find active records" placeholder={staff?'Search name or email':'Search name or slug'}
      value={search} maxLength={120} onChange={e=>{query(e.target.value);change(0)}}/>
    {feedback}
    {rows && <>
      <select aria-label={staff?'Active staff':'Active application'} name="target" required defaultValue="">
        <option value="">{staff?'Choose active staff':'Choose active application'}</option>
        {rows.items.map(r=><option key={r.membershipId||r.id} value={r.membershipId||r.id}>
          {staff?r.displayName+' · '+r.email:r.name+' · '+r.slug}
        </option>)}
      </select>
      {rows.total>10 && <Pager page={page} change={change} total={rows.total}/>}
      {staff && <RoleFields/>}
      <ErrorMessage message={error}/>
      <button className="primary">{staff?'Assign member':'Map application'}</button>
    </>}
  </form>
}

function Roster({id,admin=false,active=false,staff=false}) {
  const path = 'teams/'+id+'/members'
  const [page,change] = useState(0)
  const {write,rev,error,busy} = useWrite()
  const [rows,feedback] = useRead(path,{page,size:10},rev)
  const [invalid,fail] = useState('')
  const assign = (member,selected)=>{
    if (!selected.length) return fail('Select at least one role.')
    fail('')
    write('PUT',path+'/'+member,{roles:selected})
  }
  return <fieldset disabled={busy}>
    {admin && active && staff && <Pick key={rev} type="staff" submit={assign}/>}
    <h3>{admin?'Assigned members':'Team roster'}</h3>
    {error}<ErrorMessage message={invalid}/>{feedback}
    {rows && <>
      {!rows.items.length && <p>No members on this page.</p>}
      {rows.items.map(m=><article key={m.membershipId}>
        <strong>{m.displayName}</strong> · {m.membershipStatus}
        <p>{m.roles.join(' · ')}</p>
        {admin && <div className="bar">
          {active && m.membershipStatus==='ACTIVE' && <form onSubmit={e=>{
            e.preventDefault()
            if(confirm('Replace team roles for '+m.displayName+'?'))
              assign(m.membershipId,new FormData(e.currentTarget).getAll('roles'))
          }}>
            <RoleFields current={m.roles}/><button>Save roles</button>
          </form>}
          <button className="danger" onClick={()=>{
            if(confirm('Remove '+m.displayName+' from this team?'))
              write('DELETE',path+'/'+m.membershipId,undefined,()=>change(0))
          }}>Remove member</button>
        </div>}
      </article>)}
      <Pager page={page} total={rows.total} change={change}/>
    </>}
  </fieldset>
}

function Mappings({team}) {
  const path = 'teams/'+team.id+'/applications'
  const {write,rev,busy,error} = useWrite()
  const [rows,feedback] = useRead(path,{},rev)
  return <fieldset disabled={busy}>
    {team.status==='ACTIVE' && <Pick key={rev} type="applications" submit={app=>write('PUT',path+'/'+app)}/>}
    <h3>Mapped applications</h3>
    {error}{feedback}
    {rows && !rows.length && <p>No applications mapped.</p>}
    {rows?.map(a=><article key={a.id} className="bar">
      <Link to={'/dashboard/applications/'+a.id}>{a.name}</Link> {a.status}
      <button className="danger" onClick={()=>{
        if(confirm('Remove the mapping to '+a.name+'?')) write('DELETE',path+'/'+a.id)
      }}>Remove mapping</button>
    </article>)}
  </fieldset>
}

function Overview({team,write}) {
  const status = team.status==='ACTIVE'?'INACTIVE':'ACTIVE'
  return <>
    <h2>Team overview</h2>
    <p>{team.slug} · {team.status}</p>
    <form onSubmit={e=>{
      e.preventDefault()
      write('PATCH','teams/'+team.id,{name:e.currentTarget.elements.name.value})
    }}>
      <Field name="name" label="Team name" maxLength={120} defaultValue={team.name}/>
      <button className="primary">Save name</button>
    </form>
    <article>
      <p>Inactive teams keep their assignments and mappings. Access resumes when eligible relationships are active again.</p>
      <button className="danger" onClick={()=>{
        if(confirm('Set this team to '+status+'?')) write('PATCH','teams/'+team.id+'/status',{status})
      }}>{status==='ACTIVE'?'Activate team':'Deactivate team'}</button>
    </article>
  </>
}

function Detail({id,apps,staff}) {
  const [tab,select] = useState('Overview')
  const {write,rev,error,busy} = useWrite()
  const [team,feedback] = useRead('teams/'+id,{},rev)
  return <>
    <Link to={base}>← Teams</Link>
    {error}{feedback}
    {team && <fieldset disabled={busy}>
      <h1>{team.name}</h1>
      <div className="tabs">{['Overview','Members',...(apps?['Applications']:[])].map(label=>
        <button key={label} aria-pressed={tab===label} onClick={()=>select(label)}>{label}</button>)}</div>
      <section>
        {tab==='Overview'?<Overview team={team} write={write}/> :
          tab==='Members'?<Roster id={id} admin active={team.status==='ACTIVE'} staff={staff}/> :
          apps && <Mappings team={team}/>}
      </section>
    </fieldset>}
  </>
}

function Directory() {
  const navigate = useNavigate()
  const [creating,toggle] = useState(false)
  const [query,set] = useState({page:0,size:10,status:'',search:''})
  const [rows,feedback] = useRead('teams',query)
  const {write,error,busy} = useWrite()
  return <>
    <div className="bar"><h1>Teams</h1>
      <button className="primary" onClick={()=>toggle(!creating)}>{creating?'Cancel':'Create Team'}</button>
    </div>
    {creating && <section><form onSubmit={e=>{
      e.preventDefault()
      write('POST','teams',Object.fromEntries(new FormData(e.currentTarget)),t=>navigate(base+'/'+t.id))
    }}>
      <div className="grid">
        <Field name="name" label="Team name" maxLength={120}/>
        <Field name="slug" label="Team slug" pattern="[a-z0-9]+(-[a-z0-9]+)*" maxLength={100} hint="Permanent ID, e.g. technical-support"/>
      </div>
      <button disabled={busy} className="primary">Save team</button>{error}
    </form></section>}
    <section>
      <div className="filters">
        <input type="search" aria-label="Search teams" placeholder="Search name or slug" maxLength={120} value={query.search}
          onChange={e=>set({...query,search:e.target.value,page:0})}/>
        <select aria-label="Team status" value={query.status} onChange={e=>set({...query,status:e.target.value,page:0})}>
          <option value="">All statuses</option><option>ACTIVE</option><option>INACTIVE</option>
        </select>
      </div>
      {feedback}
      {rows && <>
        {!rows.items.length ? <p>No teams found.</p> : <table>
          <thead><tr><th>Team</th><th>Slug</th><th>Status</th><th>Members</th><th>Applications</th></tr></thead>
          <tbody>{rows.items.map(t=><tr key={t.id}>
            <td><Link to={base+'/'+t.id}>{t.name}</Link></td><td data-label="Slug">{t.slug}</td>
            <td data-label="Status">{t.status}</td><td data-label="Members">{t.memberCount}</td>
            <td data-label="Apps">{t.applicationCount}</td>
          </tr>)}</tbody></table>}
        <Pager page={query.page} total={rows.total} change={page=>set({...query,page})}/>
      </>}
    </section>
  </>
}

export function Teams(props) {
  const {id} = useParams()
  return <div className="directory applications teams">{id?<Detail key={id} id={id} {...props}/>:<Directory/>}</div>
}

export function MyTeams() {
  const {write,rev,error,busy} = useWrite()
  const [version,bump] = useState(0)
  const [rows,feedback] = useRead('my-teams',{},version)
  const [me,loading] = useRead('my-availability',{},rev+version)
  const [open,show] = useState(null)
  useEffect(()=>{
    const refresh = ()=>bump(n=>n+1)
    window.addEventListener('focus',refresh)
    const timer=setInterval(refresh,60000)
    return ()=>{window.removeEventListener('focus',refresh);clearInterval(timer)}
  },[])
  return <div className="directory applications teams">
    <h1>My Teams</h1>
    <section>
      <h2>Organization availability</h2>
      {error}{loading}
      {me && <>
        <p>{me.available?'Available':'Unavailable'} · Maximum active tickets {me.maxActiveTickets ?? 'not set'}</p>
        <button className="primary" disabled={busy || !me.maxActiveTickets} onClick={()=>
          write('PATCH','my-availability',{available:!me.available})}>
          {me.available?'Set unavailable':'Set available'}
        </button>
        {!me.maxActiveTickets && <p>An administrator must configure a positive capacity first.</p>}
      </>}
    </section>
    {feedback}
    {rows && !rows.length && <p>No active team assignments.</p>}
    {rows?.map(t=><section key={t.id}>
      <h2>{t.name}</h2><strong>{t.roles.join(' · ')}</strong>
      <p>Applications · {t.applications.map(a=>a.name).join(', ') || 'None'}</p>
      {t.canReadRoster && <>
        <button aria-expanded={open===t.id} onClick={()=>show(open===t.id?null:t.id)}>{open===t.id?'Hide roster':'View roster'}</button>
        {open===t.id && <Roster id={t.id}/>}
      </>}
    </section>)}
  </div>
}
