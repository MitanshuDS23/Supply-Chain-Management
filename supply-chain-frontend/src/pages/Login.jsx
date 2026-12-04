import { useState } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { LogIn } from 'lucide-react'
import { Auth, errMsg, statusOf } from '../api/client.js'
import { useAuth } from '../context/AuthContext.jsx'
import { useToast } from '../components/Toast.jsx'
import { Field, Input, Button } from '../components/ui.jsx'
import AuthShell from '../components/AuthShell.jsx'

function signinErrorText(err) {
  const backendMessage = err?.response?.data?.message
  // A 401 without a message from the backend means the username or password was wrong.
  if (statusOf(err) === 401 && !backendMessage) {
    return 'Invalid username/email or password'
  }
  return errMsg(err)
}

export default function Login() {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [form, setForm] = useState({ identifier: '', password: '' })
  const { login } = useAuth()
  const toast = useToast()
  const navigate = useNavigate()
  const location = useLocation()

  const doSignin = async (event) => {
    event.preventDefault()
    if (!form.identifier.trim() || !form.password) {
      setError('Enter your username or email and password')
      return
    }
    setError('')
    setBusy(true)
    try {
      // Auth.login sends the request; login() from useAuth then saves the session and returns the user.
      const response = await Auth.login(form.identifier, form.password)
      const user = login(response)
      toast.success('Welcome back', `Signed in as ${user.fullName || user.id}`)
      // Go to the page the user wanted to open before signing in.
      navigate(location.state?.from || '/', { replace: true })
    } catch (err) {
      setError(signinErrorText(err))
    } finally {
      setBusy(false)
    }
  }

  return (
    <AuthShell active="signin">
      {/* pre-line keeps the line breaks: errMsg puts every field error on its own line. */}
      {error && <div className="alert alert-error" style={{ whiteSpace: 'pre-line' }}>{error}</div>}
      <form onSubmit={doSignin}>
        <Field label="Username or email">
          <Input
            autoFocus
            autoComplete="username"
            placeholder="username or you@example.com"
            value={form.identifier}
            onChange={(event) => setForm({ ...form, identifier: event.target.value })}
            required
          />
        </Field>
        <Field label="Password">
          <Input
            type="password"
            autoComplete="current-password"
            placeholder="••••••••"
            value={form.password}
            onChange={(event) => setForm({ ...form, password: event.target.value })}
            required
          />
        </Field>
        <Button
          variant="primary"
          type="submit"
          icon={LogIn}
          disabled={busy}
          style={{ width: '100%', marginTop: 6 }}
        >
          {busy ? 'Signing in…' : 'Sign in'}
        </Button>
      </form>
    </AuthShell>
  )
}
