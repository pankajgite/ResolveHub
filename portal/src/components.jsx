import { useState } from 'react'
import AlertCircle from 'lucide-react/icons/circle-alert'
import ArrowRight from 'lucide-react/icons/arrow-right'
import Eye from 'lucide-react/icons/eye'
import EyeOff from 'lucide-react/icons/eye-off'
import LoaderCircle from 'lucide-react/icons/loader-circle'

export function Field({ name, label, error, hint, type = 'text', ...props }) {
  const [visible, toggle] = useState(false)
  const secret = type === 'password'
  const Icon = visible ? EyeOff : Eye
  return <div className="field">
    <label htmlFor={name}>{label}</label>
    <div className="control">
      <input id={name} name={name} type={visible ? 'text' : type} required
        aria-invalid={!!error} aria-describedby={error || hint ? name + '-note' : undefined} {...props} />
      {secret && <button type="button" className="eye" onClick={() => toggle(!visible)}
        aria-label={(visible ? 'Hide ' : 'Show ') + label.toLowerCase()}><Icon size={18}/></button>}
    </div>
    {(error || hint) && <small id={name + '-note'} className={error ? 'invalid' : ''}>{error || hint}</small>}
  </div>
}

export function ErrorMessage({ message }) {
  return message ? <div className="error" role="alert"><AlertCircle size={18}/>{message}</div> : null
}

export function Loading({ children }) {
  return <span className="loading" role="status"><LoaderCircle size={18}/>{children}</span>
}

export function Submit({ busy, disabled, children, pending }) {
  return <button className="primary" type="submit" disabled={disabled || busy} aria-busy={busy}>
    {busy ? <Loading>{pending}</Loading> : <>{children}<ArrowRight size={19}/></>}
  </button>
}

