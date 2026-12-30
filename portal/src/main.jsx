import React, { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, Routes, Route, Navigate, useLocation } from 'react-router-dom'
import Building2 from 'lucide-react/icons/building-2'
import UserRound from 'lucide-react/icons/user-round'
import Check from 'lucide-react/icons/check'
import MailCheck from 'lucide-react/icons/mail-check'
import CircleCheck from 'lucide-react/icons/circle-check'
import MessagesSquare from 'lucide-react/icons/messages-square'
import LockKeyhole from 'lucide-react/icons/lock-keyhole'
import '@fontsource-variable/inter/index.css'
import './styles.css'
import { Field, Submit, ErrorMessage, Loading } from './components'
import { validate } from './validation'
import { registration, messageFor } from './api'
import { Acceptance } from './Management'
import Artwork from './Artwork'
import { AuthProvider, Login, ProtectedDashboard } from './Auth'

const key = 'resolvehub.pending'
function restore() {
  try {
    const data = JSON.parse(sessionStorage.getItem(key))
    if (typeof data?.id === 'string' && Number.isFinite(data.until)) return data
  } catch { /* Storage can be blocked in private browsing. */ }
  return null
}

function Register({ onRegistered }) {
  const [errors, setErrors] = useState({})
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  async function submit(event) {
    event.preventDefault()
    if (busy) return
    const form = event.currentTarget
    const { errors, values } = validate(form)
    setErrors(errors)
    setFailure('')
    if (Object.keys(errors).length) {
      form.elements.namedItem(Object.keys(errors)[0]).focus()
      return
    }
    setBusy(true)
    try {
      const id = await registration.register(values)
      form.reset()
      onRegistered(id)
    } catch (error) {
      setFailure(messageFor(error))
    } finally { setBusy(false) }
  }
  const field = name => ({ name, error: errors[name], onChange: () => {
    if (errors[name]) setErrors({ ...errors, [name]: null })
  } })
  return <>
    <p className="eyebrow">Step 1 of 3</p>
    <h1>Create your workspace</h1>
    <p className="intro">Set up your organization and its first administrator.</p>
    <form noValidate onSubmit={submit}>
      <fieldset disabled={busy}>
        <legend><Building2/>Organization details</legend>
        <div className="grid">
          <Field {...field('organizationName')} label="Organization name" placeholder="Acme Inc." autoComplete="organization"/>
          <Field {...field('organizationSlug')} label="Organization slug" placeholder="acme-inc" autoCapitalize="none" spellCheck={false}/>
          <Field {...field('contactEmail')} label="Contact email" type="email" placeholder="contact@acme.com" autoComplete="section-org email"/>
        </div>
      </fieldset>
      <fieldset disabled={busy}>
        <legend><UserRound/>Administrator details</legend>
        <div className="grid">
          <Field {...field('adminName')} label="Administrator name" placeholder="Alex Morgan" autoComplete="name"/>
          <Field {...field('adminEmail')} label="Administrator email" type="email" placeholder="alex@acme.com" autoComplete="section-admin email"/>
          <Field {...field('password')} label="Password" type="password" placeholder="Create a password" autoComplete="new-password" hint="At least 12 characters"/>
          <Field {...field('confirmPassword')} label="Confirm password" type="password" placeholder="Repeat password" autoComplete="new-password"/>
        </div>
      </fieldset>
      <ErrorMessage message={failure}/>
      <Submit busy={busy} pending="Creating workspace…">Create workspace</Submit>
      <p className="note"><LockKeyhole size={14}/>We’ll send a verification code to your administrator email.</p>
    </form>
    <p className="note">Already registered? <Link to="/login">Sign in</Link></p>
  </>
}

function Verify({ pending, update, complete }) {
  const [code, setCode] = useState('')
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [busy, setBusy] = useState('')
  const [now, setNow] = useState(Date.now)
  const left = Math.max(0, Math.ceil((pending.until - now) / 1000))
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 500)
    return () => clearInterval(timer)
  }, [])
  async function run(action) {
    if (busy || (action === 'resend' && left)) return
    setNotice('')
    setError('')
    if (action === 'verify' && code.length !== 6) return setError('Enter all six digits.')
    setBusy(action)
    try {
      if (action === 'verify') {
        await registration.verify(pending.id, code)
        complete()
      } else {
        await registration.resend(pending.id)
        update(pending.id)
        setNow(Date.now())
        setNotice('Resend requested. Check your inbox and spam folder.')
      }
      setCode('')
    } catch (err) { setError(messageFor(err)) }
    finally { setBusy('') }
  }
  return <div className="compact">
    <MailCheck className="badge"/>
    <p className="eyebrow">Step 2 of 3</p>
    <h1>Check your email</h1>
    <p className="intro">Enter the six-digit code sent to the administrator email address.</p>
    <form noValidate onSubmit={e => { e.preventDefault(); run('verify') }}>
      <Field name="code" label="Verification code" inputMode="numeric" autoComplete="one-time-code"
        value={code} placeholder="000000" disabled={!!busy}
        onChange={e => { setCode(e.target.value.replace(/\D/g, '').slice(0, 6)); setError('') }}/>
      <ErrorMessage message={error}/>
      <Submit busy={busy === 'verify'} disabled={!!busy} pending="Verifying…">Verify email</Submit>
    </form>
    <div className="resend">Didn’t receive it? <button disabled={!!busy || left > 0} onClick={() => run('resend')}>
      {busy === 'resend' ? <Loading>Requesting…</Loading> : left ? 'Resend in ' + left + 's' : 'Resend code'}
    </button></div>
    <p role="status">{notice}</p>
  </div>
}

function Success() {
  return <div className="compact">
    <CircleCheck className="badge"/>
    <p className="eyebrow">Step 3 of 3</p>
    <h1>Workspace ready</h1>
    <p className="intro">Your email is verified and your organization is active. Sign in to continue.</p>
    <Link to="/login" className="primary">Continue to sign in</Link>
  </div>
}

function Registration() {
  const [pending, setPending] = useState(restore)
  const [verified, setVerified] = useState(false)

  const { pathname } = useLocation()
  const step = pathname === '/success' ? 2 : pathname === '/verify-email' ? 1 : 0
  const labels = ['Create workspace', 'Verify email', 'Registration complete']
  useEffect(() => {
    document.title = labels[step] + ' | ResolveHub'
    document.querySelector('main').focus()
  }, [step])
  function update(id) {
    const next = id ? { id, until: Date.now() + 60000 } : null
    setPending(next)
    try {
      if (next) sessionStorage.setItem(key, JSON.stringify(next))
      else sessionStorage.removeItem(key)
    } catch { /* In-memory state still works for this page. */ }
  }
  return <div className="page">
    <aside>
      <div className="brand"><MessagesSquare size={34} strokeWidth={2.4}/>ResolveHub</div>
      <ol aria-label="Registration progress">{labels.map((label, i) =>
        <li key={label} aria-current={i === step ? 'step' : undefined} className={i <= step ? 'active' : ''}>
          <span>{i < step || verified ? <Check size={18}/> : i + 1}</span>{label}
        </li>)}</ol>
      <Artwork/>
    </aside>
    <main tabIndex={-1}><div className="content"><Routes>
      <Route path="/register" element={pending ? <Navigate to="/verify-email" replace/> :
        <Register onRegistered={update}/>}/>
      <Route path="/verify-email" element={verified ? <Navigate to="/success" replace/> : pending ?
        <Verify pending={pending} update={update} complete={() => {
          setVerified(true); update(null)
        }}/> : <Navigate to="/register" replace/>}/>
      <Route path="/success" element={verified ? <Success/> : <Navigate to="/register" replace/>}/>
      <Route path="*" element={<Navigate to="/register" replace/>}/>
    </Routes></div></main>
  </div>
}

const root = createRoot(document.getElementById('root'))
if (import.meta.env.DEV && location.pathname === '/customer-demo') {
  import('./CustomerDemo').then(({default: CustomerDemo}) => root.render(<CustomerDemo/>))
} else root.render(<BrowserRouter>
  <AuthProvider>
    <Routes>
      <Route path="/login" element={<Login/>}/>
      <Route path="/dashboard/*" element={<ProtectedDashboard/>}/>
      <Route path="/accept-invitation" element={<Acceptance/>}/>
      <Route path="*" element={<Registration/>}/>
    </Routes>
  </AuthProvider>
</BrowserRouter>)



