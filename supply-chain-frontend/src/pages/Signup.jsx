import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { UserPlus, ShoppingBag, Factory } from 'lucide-react'
import { Auth, errMsg, fieldErrorsOf, msgOf } from '../api/client.js'
import { useAuth } from '../context/AuthContext.jsx'
import { useToast } from '../components/Toast.jsx'
import { Field, Input, Button } from '../components/ui.jsx'
import AuthShell from '../components/AuthShell.jsx'

// Self sign-up is limited to CUSTOMER (default) and SUPPLIER by the backend.
const ROLE_CHOICES = [
  { value: 'CUSTOMER', label: 'Customer', icon: ShoppingBag, hint: 'Place and track orders' },
  { value: 'SUPPLIER', label: 'Supplier', icon: Factory, hint: 'See purchase orders and invoices' },
]

// Checks the form before it is sent. Returns the first problem, or '' when everything is fine.
function validateSignup(form) {
  if (!/^[A-Za-z0-9._-]{3,50}$/.test(form.id.trim())) {
    return 'Username must be 3–50 characters (letters, digits, . _ -)'
  }
  if (!form.fullName.trim()) {
    return 'Full name is required'
  }
  if (form.password.length < 8 || form.password.length > 72) {
    return 'Password must be 8–72 characters'
  }
  if (form.password !== form.confirm) {
    return 'Passwords do not match'
  }
  return ''
}

export default function Signup() {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [fieldErrors, setFieldErrors] = useState({})
  const [form, setForm] = useState({
    id: '',
    fullName: '',
    email: '',
    password: '',
    confirm: '',
    role: 'CUSTOMER',
  })
  const { login } = useAuth()
  const toast = useToast()
  const navigate = useNavigate()

  const setField = (name, value) => setForm({ ...form, [name]: value })

  const doSignup = async (event) => {
    event.preventDefault()
    setError('')
    setFieldErrors({})
    const problem = validateSignup(form)
    if (problem) {
      setError(problem)
      return
    }
    setBusy(true)
    try {
      const response = await Auth.signup({
        id: form.id.trim(),
        fullName: form.fullName.trim(),
        email: form.email.trim(),
        password: form.password,
        role: form.role,
      })
      if (response?.token) {
        // The backend signed the new user in straight away.
        const user = login(response)
        toast.success('Account created', `Welcome, ${user.fullName || user.id}`)
        navigate('/', { replace: true })
      } else {
        toast.success('Account created', msgOf(response, 'You can now sign in'))
        navigate('/login', { replace: true })
      }
    } catch (err) {
      setError(errMsg(err))
      setFieldErrors(fieldErrorsOf(err) || {})
    } finally {
      setBusy(false)
    }
  }

  return (
    <AuthShell active="signup">
      {error && <div className="alert alert-error" style={{ whiteSpace: 'pre-line' }}>{error}</div>}
      <form onSubmit={doSignup}>
        <div className="role-pick">
          {ROLE_CHOICES.map((choice) => (
            <button
              key={choice.value}
              type="button"
              className={form.role === choice.value ? 'active' : ''}
              onClick={() => setField('role', choice.value)}
            >
              <choice.icon size={18} />
              <span><strong>{choice.label}</strong><small>{choice.hint}</small></span>
            </button>
          ))}
        </div>
        <div className="form-grid">
          <Field label="Username" error={fieldErrors.id}>
            <Input
              autoFocus
              autoComplete="username"
              placeholder="jdoe"
              value={form.id}
              onChange={(e) => setField('id', e.target.value)}
              required
            />
          </Field>
          <Field label="Full name" error={fieldErrors.fullName}>
            <Input
              placeholder="Jane Doe"
              value={form.fullName}
              onChange={(e) => setField('fullName', e.target.value)}
              required
            />
          </Field>
        </div>
        <Field label="Email" error={fieldErrors.email}>
          <Input
            type="email"
            autoComplete="email"
            placeholder="you@example.com"
            value={form.email}
            onChange={(e) => setField('email', e.target.value)}
            required
          />
        </Field>
        <div className="form-grid">
          <Field label="Password" hint="min 8 chars" error={fieldErrors.password}>
            <Input
              type="password"
              autoComplete="new-password"
              placeholder="••••••••"
              value={form.password}
              onChange={(e) => setField('password', e.target.value)}
              required
            />
          </Field>
          <Field label="Confirm password">
            <Input
              type="password"
              autoComplete="new-password"
              placeholder="••••••••"
              value={form.confirm}
              onChange={(e) => setField('confirm', e.target.value)}
              required
            />
          </Field>
        </div>
        <Button
          variant="primary"
          type="submit"
          icon={UserPlus}
          disabled={busy}
          style={{ width: '100%', marginTop: 6 }}
        >
          {busy ? 'Creating…' : 'Create account'}
        </Button>
      </form>
    </AuthShell>
  )
}
