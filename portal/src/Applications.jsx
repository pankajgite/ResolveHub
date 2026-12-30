import { useEffect, useState, useRef } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { organization } from './authApi'
import { Field, ErrorMessage, Loading } from './components'
import './applications.css'

const base = '/dashboard/applications'
const date = value => value ? new Date(value).toLocaleString() : 'Never'
const tabs = ['Overview','Integration Keys','Allowed Origins','Widget Settings','Integration Guide','Teams']
const paths = ['', '/keys', '/origins', '/widget-config', '', '/teams']

function Copy({ value }) {
  const [message, set] = useState('Copy')
  return <button type="button" onClick={async () => {
    try { await navigator.clipboard.writeText(value); set('Copied') }
    catch { set('Select and copy manually') }
  }}>{message}</button>
}

function Secret({ value, close }) {
  const ref = useRef()
  useEffect(() => { ref.current.showModal() }, [])
  return <dialog ref={ref} aria-label="Backend secret" onCancel={close}>
    <p className="eyebrow">One-time credential</p>
    <h2>Save your backend secret</h2>
    <p>You cannot retrieve it again. Store it in your backend secret manager. Rotation immediately invalidates the old credential.</p>
    <code>{value}</code>
    <div className="bar"><Copy value={value}/><button className="primary" onClick={close}>Done</button></div>
  </dialog>
}

function DetailsForm({ app, save }) {
  return <form onSubmit={event => {
    event.preventDefault()
    save(Object.fromEntries(new FormData(event.currentTarget)))
  }}>
    <div className="grid">
      <Field label="Application name" name="name" maxLength={150} defaultValue={app?.name}/>
      <Field label="Slug" name="slug" maxLength={100} pattern="[a-z0-9]+(-[a-z0-9]+)*"
        defaultValue={app?.slug} disabled={!!app} hint="Permanent identifier, e.g. hr-portal"/>
    </div>
    <Field label="Description" name="description" maxLength={2000} required={false} defaultValue={app?.description || ''}/>
    <button className="primary">{app ? 'Save changes' : 'Create and issue keys'}</button>
  </form>
}

function Keys({ rows, write, manageKeys }) {
  return <>
    <h2>Integration Keys</h2>
    <p>Public keys identify an application. Keep backend secrets on your server. Expired keys must be rotated or revoked.</p>
    {['PUBLIC_WIDGET','SECRET_API'].map(kind => {
      const history = rows.filter(k => k.kind === kind)
      const current = history.find(k => k.status === 'ACTIVE')
      const title = kind === 'PUBLIC_WIDGET' ? 'Public widget key' : 'Secret backend key'
      return <article key={kind}>
        <div className="bar"><h3>{title}</h3><strong>{current ? current.expiresAt && Date.parse(current.expiresAt)<=Date.now() ? 'Expired' : 'Active' : 'No active key'}</strong></div>
        {current && <>
          {current.publicValue && <><code>{current.publicValue}</code><Copy value={current.publicValue}/></>}
          <p>{current.label} · ID {current.id}</p>
          <p>Issued {date(current.issuedAt)} · Expires {date(current.expiresAt)}</p>
        </>}
        {manageKeys && <form onSubmit={event => {
          event.preventDefault()
          const data = Object.fromEntries(new FormData(event.currentTarget))
          if (data.expiresAt) data.expiresAt = new Date(data.expiresAt).toISOString()
          else delete data.expiresAt
          if (!data.label) delete data.label
          if (current) {
            if (confirm('Rotate ' + title + '? The old key stops working immediately.'))
              write('POST','/keys/'+current.id+'/rotate',data)
          } else write('POST','/keys',{...data,kind})
        }}>
          <div className="grid">
            <label>New label (optional)<input name="label" maxLength={100}/></label>
            <label>New expiry (optional)<input type="datetime-local" name="expiresAt"/></label>
          </div>
          <div className="bar">
            <button className="primary">{current ? 'Rotate' : 'Issue'} {title.toLowerCase()}</button>
            {current && <button className="danger" type="button" onClick={() => {
              if (confirm('Revoke ' + title + ' immediately?')) write('POST','/keys/'+current.id+'/revoke')
            }}>Revoke {title.toLowerCase()}</button>}
          </div>
        </form>}
        <details><summary>Revoked keys ({history.length - (current ? 1 : 0)})</summary>
          {history.filter(k => k.status === 'REVOKED').map(k => <p key={k.id}>{k.label} {k.id} · Revoked {date(k.revokedAt)}</p>)}
        </details>
      </article>
    })}
  </>
}

function Origins({ rows, write }) {
  return <>
    <h2>Allowed Origins</h2>
    <form onSubmit={e => {
      e.preventDefault()
      write('POST','/origins',{origin:e.currentTarget.origin.value.trim()})
    }}>
      <Field name="origin" label="Exact origin" type="url" maxLength={500} placeholder="https://hr.example.org"
        hint="Use HTTPS with an optional port. No path, trailing slash or wildcard."/>
      <button className="primary">Add origin</button>
    </form>
    {!rows.length && <p>No origins configured.</p>}
    {rows.map(o => <article className="bar" key={o.id}>{o.origin}
      <button className="danger" onClick={() => {
        if (confirm('Remove '+o.origin+'? Removing the last origin disables the widget.')) write('DELETE','/origins/'+o.id)
      }}>Remove</button>
    </article>)}
  </>
}

function Widget({ config, write }) {
  const [data,set] = useState(config)
  const theme = data.theme
  const update = patch => set({...data,...patch})
  return <>
    <h2>Widget Settings</h2>
    <form onSubmit={e => { e.preventDefault(); write('PUT','/widget-config',data) }}>
      <div className="grid">
        <Field name="displayName" label="Display name" maxLength={100} value={data.displayName} onChange={e=>update({displayName:e.target.value})}/>
        <Field name="welcome" label="Welcome message" maxLength={500} required={false} value={data.welcomeMessage || ''} onChange={e=>update({welcomeMessage:e.target.value})}/>
        <Field name="color" type="color" label="Primary color" value={theme.primaryColor}
          onChange={e=>update({theme:{...theme,primaryColor:e.target.value}})}/>
        <label>Position<select value={theme.position} onChange={e=>update({theme:{...theme,position:e.target.value}})}>
          <option value="BOTTOM_RIGHT">Bottom right</option><option value="BOTTOM_LEFT">Bottom left</option>
        </select></label>
      </div>
      <label className="enable"><input type="checkbox" checked={data.enabled} onChange={e=>update({enabled:e.target.checked})}/>Enable widget</label>
      <p>Requires a valid public key and at least one allowed origin.</p>
      <button className="primary">Save widget</button>
    </form>
    <h3>Preview</h3>
    <div className="sample" style={{justifyContent:theme.position==='BOTTOM_LEFT'?'start':'end'}}>
      <div style={{borderTopColor:theme.primaryColor}}><strong>{data.displayName}</strong><p>{data.welcomeMessage}</p></div>
    </div>
  </>
}

function Guide() {
  return <>
    <h2>Integration Guide</h2>
    <strong>Illustrative only. The widget and SDK are not implemented yet.</strong>
    <p>Allow your exact HTTPS site origin first. Only the public widget key belongs in frontend code. It identifies the app and cannot authenticate customers.</p>
    <code>ResolveHubWidget.init(&#123; publicKey: 'YOUR_PUBLIC_KEY' &#125;)</code>
    <p>Load the backend secret from your server environment. Never bundle it into your site. If lost, rotate and update the server immediately.</p>
    <code>ResolveHubClient.create(System.getenv("RESOLVEHUB_SECRET"))</code>
  </>
}

function Workspace({ id, manageKeys, manageTeams }) {
  const navigate = useNavigate()
  const [tab,select] = useState(0)
  const [query,filter] = useState({page:0,size:10,search:'',status:'',sort:'name'})
  const [creating,create] = useState(false)
  const [result,set] = useState(null)
  const [revision,reload] = useState(0)
  const [busy,lock] = useState(false)
  const [error,fail] = useState('')
  const [notice,notify] = useState('')
  const [once,reveal] = useState(null)
  const root = id ? 'applications/'+id : 'applications'

  useEffect(() => {
    let current = true
    set(null)
    fail('')
    const timer = setTimeout(async () => {
      try {
        const app = await organization('GET',root,undefined,id ? undefined : query)
        const detail = id && paths[tab] ? await organization('GET',root+paths[tab]) : null
        if (current) set({app,detail,tab})
      } catch {
        if (current) fail('Could not load applications. Check access and try again.')
      }
    },id ? 0 : 200)
    return () => { current=false; clearTimeout(timer) }
  },[root,id,tab,query,revision])

  async function write(method,path,data) {
    if (busy) return
    lock(true)
    fail('')
    notify('')
    try {
      const response = await organization(method,root+path,data)
      if (response?.secret) reveal({value:response.secret,id:response.application?.id})
      if (!id) create(false)
      reload(n=>n+1)
      notify('Changes saved.')
    } catch (e) {
      fail(({
        400:'Check your values. Use plain text, an exact origin or a future expiry.',
        401:'Session renewed or expired. Check the current state before trying again.',
        403:'You do not have permission for this operation.',
        404:'This resource is unavailable.',
        409:'Check for a duplicate slug, origin or active key. Enabling requires an origin and valid public key.',
      })[e.response?.status] || 'Could not confirm the change. Reload before retrying. Rotate any lost secret.')
    } finally { lock(false) }
  }
  function change(patch) {
    filter({...query,page:0,...patch})
    notify('')
  }
  const app = result?.tab === tab ? result.app : null
  const next = app?.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'
  return <div className="directory applications">
    {id ? <Link to={base}>← Applications</Link> : <p className="eyebrow">Workspace</p>}
    <fieldset disabled={busy}>
      <div className="bar">
        <h1>{id ? app?.name || 'Application' : 'Applications'}</h1>
        {!id && manageKeys && <button className="primary" onClick={()=>create(!creating)}>{creating?'Cancel':'Create Application'}</button>}
      </div>
      {creating && <section><h2>New application</h2><DetailsForm save={data=>write('POST','',data)}/></section>}
      {id && <div className="tabs">{tabs.slice(0,manageTeams ? 6 : 5).map((label,i)=>
        <button key={label} aria-pressed={tab===i} onClick={()=>{select(i);notify('')}}>{label}</button>)}</div>}
      <ErrorMessage message={error}/>
      {notice && <p role="status" className="notice">{notice}</p>}
      {!id && <div className="filters">
        <input type="search" placeholder="Search name or slug" aria-label="Search applications" maxLength={150} value={query.search} onChange={e=>change({search:e.target.value})}/>
        <select aria-label="Application status" value={query.status} onChange={e=>change({status:e.target.value})}>
          <option value="">All statuses</option><option>ACTIVE</option><option>INACTIVE</option>
        </select>
        <select aria-label="Sort applications" value={query.sort} onChange={e=>change({sort:e.target.value})}>
          <option value="name">Name</option><option value="slug">Slug</option><option value="createdAt">Newest first</option>
        </select>
      </div>}
      {!result && !error && <Loading>Loading applications…</Loading>}
      {!result && error && <button onClick={()=>reload(n=>n+1)}>Retry</button>}
      {app && <section>
        {!id ? <>
          {!app.items.length ? <p>No applications found.</p> :
          <table><thead><tr><th>Application</th><th>Slug</th><th>Status</th><th>Created</th></tr></thead>
            <tbody>{app.items.map(a=><tr key={a.id}>
              <td><Link to={base+'/'+a.id}>{a.name}</Link></td><td data-label="Slug">{a.slug}</td>
              <td data-label="Status">{a.status}</td><td data-label="Created">{date(a.createdAt)}</td>
            </tr>)}</tbody></table>}
          <div className="pager">
            <button disabled={!query.page} onClick={()=>change({page:query.page-1})}>Previous</button>
            Page {query.page+1} · {app.total} total
            <button disabled={(query.page+1)*query.size>=app.total} onClick={()=>change({page:query.page+1})}>Next</button>
          </div>
        </> : tab===0 ? <>
          <div className="bar"><h2>Overview</h2><strong>{app.status}</strong></div>
          <p>Created {date(app.createdAt)} · Updated {date(app.updatedAt)}</p>
          <DetailsForm key={revision} app={app} save={data=>write('PATCH','',data)}/>
          <article><p>Deactivation blocks all keys. Reactivation restores unexpired active keys only.</p>
            <button className="danger" onClick={()=>{
              if (confirm('Set application to '+next+'?')) write('PATCH','/status',{status:next})
            }}>{next==='ACTIVE'?'Activate':'Deactivate'}</button>
          </article>
        </> : tab===1 ? <Keys rows={result.detail} write={write} manageKeys={manageKeys}/>
          : tab===2 ? <Origins rows={result.detail} write={write}/>
          : tab===3 ? <Widget config={result.detail} write={write}/>
          : tab===5 ? <><h2>Mapped teams</h2>
            {!result.detail.length && <p>No teams mapped.</p>}
            {result.detail.map(t=><article key={t.id}><Link to={'/dashboard/teams/'+t.id}>{t.name}</Link> · {t.status}</article>)}
            <p>Manage mappings from the Applications tab of each team.</p></> : <Guide/>}
      </section>}
    </fieldset>
    {once && <Secret value={once.value} close={()=>{
      reveal(null)
      if (once.id) navigate(base+'/'+once.id)
    }}/>}
  </div>
}

export default function Applications({ manageKeys, manageTeams }) {
  const { id } = useParams()
  return <Workspace key={(id || 'list')+manageKeys+manageTeams} id={id} manageKeys={manageKeys} manageTeams={manageTeams}/>
}
