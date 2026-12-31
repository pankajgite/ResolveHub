import { createContext, useContext, useEffect, useState } from 'react'
import { Settings, StaffManagement } from './Management'
import Applications from './Applications'
import Desk from './Desk'
import {TeamTickets} from './Desk'
import { Teams, MyTeams } from './Teams'
import { Link, NavLink, Navigate, Routes, Route, useNavigate } from 'react-router-dom'
import MessagesSquare from 'lucide-react/icons/messages-square'
import LogOut from 'lucide-react/icons/log-out'
import { Field, ErrorMessage, Submit, Loading } from './components'
import Artwork from './Artwork'
import * as api from './authApi'
import './auth.css'

const Auth = createContext(null)
export const useAuth = () => useContext(Auth)

export function AuthProvider({ children }) {
  const [user, setUser] = useState(null)
  const [initializing, setInitializing] = useState(location.pathname === '/dashboard' || location.pathname.startsWith('/dashboard/'))
  useEffect(() => {
    const unsubscribe = api.observeSession(setUser)
    if (initializing) {
      api.currentUser().then(setUser).catch(() => setUser(null)).finally(() => setInitializing(false))
    }
    return unsubscribe
  }, [initializing])
  return <Auth.Provider value={{ user, initializing, login: api.login, logout: api.logout, setUser }}>
    {children}
  </Auth.Provider>
}

function Brand() {
  return <div className="brand"><MessagesSquare size={34} strokeWidth={2.4}/>ResolveHub</div>
}

export function Login() {
  const { login } = useAuth()
  const navigate = useNavigate()
  const [errors, setErrors] = useState({})
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  useEffect(() => { document.title = 'Staff sign in | ResolveHub' }, [])

  async function submit(event) {
    event.preventDefault()
    if (busy) return
    const form = event.currentTarget
    const values = Object.fromEntries(new FormData(form))
    values.email = values.email.trim().toLowerCase()
    values.organizationSlug = values.organizationSlug.trim().toLowerCase()
    const invalid = {}
    if (!/^[a-z0-9]+(-[a-z0-9]+)*$/.test(values.organizationSlug) || values.organizationSlug.length > 100)
      invalid.organizationSlug = 'Enter your organization slug.'
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(values.email) || values.email.length > 320)
      invalid.email = 'Enter a valid staff email.'
    if (!values.password.trim() || new TextEncoder().encode(values.password).length > 72)
      invalid.password = 'Enter your password (up to 72 bytes).'
    setFailure('')
    setErrors(invalid)
    if (Object.keys(invalid).length) {
      form.elements.namedItem(Object.keys(invalid)[0]).focus()
      return
    }
    setBusy(true)
    try {
      await login(values)
      form.reset()
      navigate('/dashboard', { replace: true })
    } catch (error) {
      setFailure(error.response?.status === 401 ? 'Unable to sign in. Check your details and try again.' :
        'Sign in is unavailable. Please try again.')
    } finally { setBusy(false) }
  }

  return <div className="page login">
    <aside><Brand/><Artwork/></aside>
    <main><div className="content compact">
      <p className="eyebrow">Staff portal</p>
      <h1>Welcome back</h1>
      <p className="intro">Sign in to your organization’s workspace.</p>
      <form onSubmit={submit} noValidate>
        <fieldset disabled={busy}>
          <Field name="organizationSlug" label="Organization slug" placeholder="acme-inc" autoCapitalize="none" error={errors.organizationSlug}/>
          <Field name="email" type="email" label="Email" placeholder="alex@acme.com" autoComplete="username" error={errors.email}/>
          <Field name="password" type="password" label="Password" autoComplete="current-password" error={errors.password}/>
        </fieldset>
        <ErrorMessage message={failure}/>
        <Submit busy={busy} pending="Signing in…">Sign in</Submit>
      </form>
      <p className="note">New to ResolveHub? <Link to="/register">Create a workspace</Link></p>
    </div></main>
  </div>
}

export function ProtectedDashboard() {
  const { user, initializing } = useAuth()
  if (initializing) return <main className="checking"><Loading>Checking your session…</Loading></main>
  return user ? <Dashboard/> : <Navigate to="/login" replace/>
}

function Dashboard() {
  const { user, logout, setUser } = useAuth()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  useEffect(() => {
    document.title = 'Dashboard | ResolveHub'
    let active = true
    const check = () => api.currentUser().then(data => {
      if (active) { setUser(data); setError('') }
    }).catch(() => { if (active) setError('Could not check your session. Please retry.') })
    const timer = setInterval(check, 60000)
    window.addEventListener('focus', check)
    window.addEventListener('resolvehub:forbidden', check)
    return () => {
      active = false
      clearInterval(timer)
      window.removeEventListener('focus', check)
      window.removeEventListener('resolvehub:forbidden', check)
    }
  }, [setUser])
  async function signOut() {
    setBusy(true)
    try { await logout() }
    catch { setError('Sign out failed. Please try again.'); setBusy(false) }
  }
  const can = permission => user.permissions.includes(permission)
  const settings = can('TENANT_READ')
  const staff = can('STAFF_MANAGE')
  const admin = user.roles.includes('ORG_ADMIN')
  const apps = admin && can('APPLICATION_MANAGE')
  const teams = admin && can('TEAM_MANAGE')
  return <div className="dashboard">
    <aside><Brand/><nav aria-label="Workspace">
      <NavLink end to="/dashboard">Dashboard</NavLink>
      {settings && <NavLink to="/dashboard/organization">Organization Settings</NavLink>}
      {staff && <NavLink to="/dashboard/staff">Staff Management</NavLink>}
      {apps && <NavLink to="/dashboard/applications">Applications</NavLink>}
      {apps && can('TICKET_READ') && <NavLink to="/dashboard/tickets">Tickets</NavLink>}
      {apps && can('TICKET_CATEGORY_READ') && <NavLink to="/dashboard/categories">Categories</NavLink>}
      {teams && <NavLink to="/dashboard/teams">Teams</NavLink>}
      <NavLink to="/dashboard/my-tickets">My Tickets</NavLink>
      <NavLink to="/dashboard/my-teams">My Teams</NavLink>
    </nav></aside>
    <div>
      <header><strong>{user.organizationName}</strong>
        <button onClick={signOut} disabled={busy}><LogOut size={18}/>{busy ? 'Signing out…' : 'Sign out'}</button>
      </header>
      <main>
        <ErrorMessage message={error}/>
        <Routes>
          {apps && <Route path="applications/:id?" element={<Applications key={user.membershipId} manageTeams={teams} manageKeys={can('API_KEY_ROTATE')}/>}/>}
          {teams && <Route path="teams/:id?" element={<Teams key={user.membershipId} apps={apps} staff={staff}/>}/>}
          {apps && can('TICKET_READ') && <Route path="tickets" element={<Desk key={'tickets'+user.membershipId} route={can('TICKET_ROUTE_MANAGE')} assign={can('TICKET_ASSIGN')}/>}/>}
          <Route path="my-tickets" element={<TeamTickets key={user.membershipId}/>}/>
          {apps && can('TICKET_CATEGORY_READ') && <Route path="categories" element={<Desk key={'categories'+user.membershipId} categories manage={can('TICKET_CATEGORY_MANAGE')}/>}/>}
          <Route path="my-teams" element={<MyTeams key={user.membershipId}/>}/>
          {settings && <Route path="organization" element={<Settings editable={admin && can('TENANT_MANAGE')} onUpdate={name => setUser(u => u && ({...u,organizationName:name}))}/>}/>}
          {staff && <Route path="staff" element={<StaffManagement user={user} admin={admin}/>}/>}
          <Route path="*" element={<Navigate to="/dashboard" replace/>}/>
          <Route index element={<>
        <p className="eyebrow">Workspace overview</p>
        <h1>Welcome, {user.displayName}</h1>
        <section>
          <h2>Your account</h2>
          <dl>
            <dt>Staff email</dt><dd>{user.email}</dd>
            <dt>Organization</dt><dd>{user.organizationName}</dd>
            <dt>Workspace slug</dt><dd>{user.organizationSlug}</dd>
            <dt>Assigned roles</dt><dd>{user.roles.length ? user.roles.map(role => <span key={role}>{role}</span>) : 'No roles assigned'}</dd>
          </dl>
        </section>
          </>}/>
        </Routes>
      </main>
    </div>
  </div>
}
