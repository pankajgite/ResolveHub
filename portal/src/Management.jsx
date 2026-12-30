import { useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import UserPlus from 'lucide-react/icons/user-plus'
import MessagesSquare from 'lucide-react/icons/messages-square'
import Artwork from './Artwork'
import { Field, Submit, Loading, ErrorMessage } from './components'
import { organization, acceptInvitation } from './authApi'
import './management.css'
import { Capacity } from './Teams'

const date = value => value ? new Date(value).toLocaleDateString() : '—'
function explain(error) {
  return ({
    400: 'Check the information you entered.',
    403: 'You no longer have permission to do this.',
    404: 'This membership is unavailable.',
    409: 'This account or membership is not eligible for that action.',
    429: 'Invitation limit reached. Wait before requesting another email.',
  })[error.response?.status] || 'Could not complete your request. Please try again.'
}

export function Settings({ editable, onUpdate }) {
  const [org, setOrg] = useState()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [saved, setSaved] = useState(false)
  useEffect(() => {
    organization('GET').then(setOrg).catch(e => setError(explain(e)))
  }, [])
  async function save(event) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    setBusy(true)
    setError('')
    setSaved(false)
    try {
      const next = await organization('PATCH', '', {
        name: form.get('name').trim(), contactEmail: form.get('contactEmail').trim(),
      })
      setOrg(next)
      onUpdate(next.name)
      setSaved(true)
    } catch (e) { setError(explain(e)) }
    finally { setBusy(false) }
  }
  return <>
    <p className="eyebrow">Workspace</p>
    <h1>Organization Settings</h1>
    <ErrorMessage message={error}/>
    {!org && !error && <Loading>Loading settings…</Loading>}
    {org && <section>
      <h2>Organization details</h2>
      <form onSubmit={save} onChange={() => setSaved(false)}>
        <fieldset disabled={!editable || busy} className="grid">
          <Field label="Organization name" name="name" defaultValue={org.name} maxLength={150}/>
          <Field label="Contact email" name="contactEmail" type="email" defaultValue={org.contactEmail || ''} maxLength={320}/>
          <Field label="Organization slug" name="slug" readOnly value={org.slug}/>
          <Field label="Status" name="status" readOnly value={org.status}/>
        </fieldset>
        <p className="intro">Created {date(org.createdAt)} · Updated {date(org.updatedAt)}</p>
        {editable && <Submit busy={busy} pending="Saving…">Save changes</Submit>}
        {saved && <p role="status" className="notice">Organization updated.</p>}
      </form>
    </section>}
  </>
}

const transitions = {
  ACTIVE: [['Suspend','SUSPENDED'],['Revoke','REVOKED']],
  SUSPENDED: [['Reactivate','ACTIVE'],['Revoke','REVOKED']],
}

function Actions({ member, run, disabled }) {
  const isAdmin = member.roles.includes('ORG_ADMIN')
  return <div className="actions">
    {member.status === 'INVITED' && <>
      <button disabled={disabled} onClick={() => run(member,'Resend','POST','resend-invitation')}>Resend</button>
      <button disabled={disabled} onClick={() => run(member,'Cancel invitation','POST','cancel-invitation')}>Cancel invitation</button>
    </>}
    {member.status === 'ACTIVE' && <button disabled={disabled}
      onClick={() => run(member,isAdmin ? 'Remove admin' : 'Grant admin','PUT','admin-role',{enabled: !isAdmin})}>
      {isAdmin ? 'Remove admin' : 'Grant admin'}
    </button>}
    {transitions[member.status]?.map(([label,status]) =>
      <button disabled={disabled} key={status} onClick={() => run(member,label,'PATCH','status',{status})}>{label}</button>)}
  </div>
}

export function StaffManagement({ user, admin }) {
  const [filter, setFilter] = useState({page:0, size:10, search:'', status:'', sort:'name'})
  const [result, setResult] = useState()
  const [inviting, setInviting] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [loading, setLoading] = useState(true)
  useEffect(() => {
    let active = true
    setLoading(true)
    setError('')
    const timer = setTimeout(async () => {
      try {
        const page = await organization('GET','staff',undefined,{...filter,status:filter.status || undefined})
        if (active) {
          setResult(page)
          if (!page.items.length && filter.page > 0) setFilter({...filter,page:filter.page-1})
        }
      } catch (e) {
        if (active) { setResult(null); setError(explain(e)) }
      } finally { if (active) setLoading(false) }
    }, 220)
    return () => { active = false; clearTimeout(timer) }
  }, [filter])

  async function change(member, label, method, operation, data) {
    if (busy || (member && !window.confirm(label + ' for ' + member.email + '?'))) return
    setBusy(true)
    setError('')
    setNotice('')
    try {
      const path = member ? 'staff/' + member.membershipId + '/' + operation : 'staff/invitations'
      const response = await organization(method,path,data)
      setInviting(false)
      setNotice(response?.code === 'INVITATION_PENDING' ? 'Invitation pending. Delivery is not guaranteed.' : 'Membership updated.')
      setFilter({...filter})
    } catch (e) { setError(explain(e)) }
    finally { setBusy(false) }
  }

  function invite(event) {
    event.preventDefault()
    const data = Object.fromEntries(new FormData(event.currentTarget))
    change(null,'Invite','POST',null,data)
  }

  function update(key, value) {
    setFilter({...filter,page:0,[key]:value})
    setNotice('')
  }
  return <div className="directory">
    <p className="eyebrow">Workspace</p>
    <div className="bar">
      <h1>Staff Management</h1>
      {admin && <button className="primary" onClick={() => setInviting(!inviting)}>
        <UserPlus size={18}/>{inviting ? 'Close form' : 'Invite staff'}
      </button>}
    </div>
    {admin && inviting && <section>
      <h2>Invite an employee</h2>
      <form onSubmit={invite}>
        <div className="grid">
          <Field name="displayName" label="Display name" maxLength={150}/>
          <Field name="email" label="Staff email" type="email" maxLength={320}/>
        </div>
        <Submit busy={busy} pending="Creating invitation…">Send invitation</Submit>
      </form>
    </section>}
    <ErrorMessage message={error}/>
    {notice && <p role="status" className="notice">{notice}</p>}
    <section>
      <div className="filters">
        <input type="search" aria-label="Search staff" placeholder="Search name or email" maxLength={320}
          value={filter.search} onChange={e => update('search',e.target.value)}/>
        <select aria-label="Membership status" value={filter.status} onChange={e => update('status',e.target.value)}>
          <option value="">All statuses</option>
          {['ACTIVE','INVITED','SUSPENDED','REVOKED'].map(s => <option key={s}>{s}</option>)}
        </select>
        <select aria-label="Sort by" value={filter.sort} onChange={e => update('sort',e.target.value)}>
          <option value="name">Name</option><option value="email">Email</option><option value="createdAt">Newest first</option>
        </select>
      </div>
      {loading ? <Loading>Loading staff…</Loading> : result && <>
        {!result.items.length ? <p>No staff found.</p> :
          <table aria-label="Organization staff">
            <thead><tr><th>Staff member</th><th>Status</th><th>Roles</th><th>Joined</th><th>Capacity</th><th>Actions</th></tr></thead>
            <tbody>{result.items.map(m => <tr key={m.membershipId}>
              <td><strong>{m.displayName}</strong><small>{m.email}</small></td>
              <td data-label="Status">{m.status}</td>
              <td data-label="Roles">{m.roles.join(', ') || 'None'}</td>
              <td data-label="Joined">{date(m.joinedAt)}</td>
              <td><Capacity member={m} editable={admin && m.membershipId!==user.membershipId && m.status==='ACTIVE'}
                refresh={()=>setFilter({...filter})}/></td>
              <td>{m.membershipId === user.membershipId ? 'You' : admin &&
                <Actions member={m} run={change} disabled={busy}/>}</td>
            </tr>)}</tbody>
          </table>}
        <div className="pager">
          <button disabled={!filter.page} onClick={() => update('page',filter.page-1)}>Previous</button>
          <span>Page {filter.page+1} · {result.total} total</span>
          <button disabled={(filter.page+1)*filter.size >= result.total} onClick={() => update('page',filter.page+1)}>Next</button>
        </div>
      </>}
    </section>
  </div>
}

// Capture before BrowserRouter initializes. The secret exists only for this page load.
function capture() {
  if (location.pathname !== '/accept-invitation') return null
  const params = new URLSearchParams(location.hash.slice(1))
  history.replaceState(history.state,'',location.pathname)
  return {challengeId:params.get('challengeId'),token:params.get('token')}
}
let invitation = capture()

export function Acceptance() {
  const navigate = useNavigate()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const valid = invitation?.challengeId && invitation?.token
  async function join(e) {
    e.preventDefault()
    const data = new FormData(e.currentTarget)
    const password = data.get('password')
    if (password !== data.get('confirmation')) return setError('Passwords must match.')
    setBusy(true)
    try {
      await acceptInvitation({...invitation,password})
      invitation = null
      navigate('/login',{replace:true})
    } catch (failure) {
      setError(failure.response?.status === 400
        ? 'Invalid or expired invitation, or incorrect password. Check your latest invitation.'
        : 'Could not accept this invitation. Please try again.')
    } finally { setBusy(false) }
  }
  return <div className="page login">
    <aside><div className="brand"><MessagesSquare/>ResolveHub</div><Artwork/></aside>
    <main><div className="content compact">
      <p className="eyebrow">Staff invitation</p><h1>Join your workspace</h1>
      {valid ? <form onSubmit={join}>
        <p className="intro">Already registered? Use your current ResolveHub password. Otherwise choose a new password with at least 12 characters and at most 72 UTF-8 bytes.</p>
        <fieldset disabled={busy}>
          <Field label="Password" type="password" name="password" maxLength={72}/>
          <Field label="Confirm password" name="confirmation" type="password" maxLength={72}/>
        </fieldset>
        <ErrorMessage message={error}/>
        <Submit busy={busy} pending="Joining…">Accept invitation</Submit>
      </form> : <p className="intro">Invitation missing. Reopen the latest link from your email.</p>}
      <p className="note"><Link to="/login">Back to sign in</Link></p>
    </div></main>
  </div>
}
