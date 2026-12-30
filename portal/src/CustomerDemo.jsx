import { useState } from 'react'
import { CustomerDesk } from './Desk'
import axios from 'axios'
import { Field, ErrorMessage } from './components'

const api = axios.create({baseURL:'/api/v1/auth/', timeout:20000})
const messages = {
  400:'Check the email or code. Codes expire after five minutes.',
  401:'This session, key or browser origin is no longer valid.',
  403:'This action is unavailable for the current session.',
  429:'Too many requests. Wait before requesting another code.',
}

export default function CustomerDemo() {
  const [session,set] = useState(null)
  const [challenge,save] = useState('')
  const [error,fail] = useState('')
  const [busy,lock] = useState(false)
  const [notice,inform] = useState('')
  async function send(path,body) {
    if (busy) return
    lock(true)
    fail('')
    inform('')
    try {
      const headers = session ? {Authorization:'Bearer '+session.accessToken} : {}
      const {data} = await api.post(path,body,{headers})
      if (path==='otp/request') {
        save(data.challengeId)
        inform('Request accepted. Check your inbox for the latest code.')
      } else if (path==='customer/context') {
        set({...session,session:data})
        inform('Session checked.')
      } else {
        save('')
        set(path==='customer/logout' ? null : data)
        if (path==='otp/verify') inform('Email verified. The guest session has been converted and revoked.')
        if (path==='customer/logout') inform('Signed out.')
      }
    } catch (e) {
      const status=e.response?.status
      if (status===401) { set(null); save('') }
      fail(messages[status] || 'Could not confirm the request. Check the session before retrying.')
    } finally { lock(false) }
  }
  function submit(path) {
    return e=>{
      e.preventDefault()
      const form=Object.fromEntries(new FormData(e.currentTarget))
      if (path==='otp/verify') {
        form.challengeId=challenge
        e.currentTarget.reset()
      }
      send(path,form)
    }
  }
  const current=session?.session
  return <div className="dashboard" style={{display:'block'}}>
    <main style={{maxWidth:830,margin:'auto'}}>
      <p className="eyebrow">Development only</p>
      <h1>Customer authentication</h1>
      <p className="intro">Enable the widget and allow this exact origin in your application settings.</p>
      <code>{location.origin}</code>
      <section aria-busy={busy}>
        <fieldset disabled={busy} style={{border:0,padding:0,minWidth:0}}>
          {!current ? <form onSubmit={submit('guest')}>
            <Field label="Public widget key" name="publicKey" maxLength={150} autoComplete="off"/>
            <button className="primary">Start guest session</button>
          </form> : <>
            <h2>{current.sessionType}</h2>
            <p>Expires {new Date(current.expiresAt).toLocaleString()}</p>
            {current.sessionType==='GUEST' && <>
              <form onSubmit={submit('otp/request')} style={{marginTop:24}}>
                <Field label="Email address" type="email" name="email" maxLength={320}/>
                <button className="primary">{challenge?'Request another code':'Request code'}</button>
              </form>
              {challenge && <form onSubmit={submit('otp/verify')} style={{marginTop:24}}>
                <Field label="Six-digit code" name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6}/>
                <button className="primary">Verify and convert guest</button>
              </form>}
            </>}
            <div className="pager">
              <button onClick={()=>send('customer/context')}>Check session</button>
              <button onClick={()=>send('customer/logout')}>Log out</button>
            </div>
          </>}
        </fieldset>
        {notice && <p className="notice" role="status">{notice}</p>}
        <ErrorMessage message={error}/>
        {['EMAIL_VERIFIED','APP_VERIFIED'].includes(current?.sessionType) &&
          <CustomerDesk key={current.sessionId} token={session.accessToken}/>}
      </section>
    </main>
  </div>
}
