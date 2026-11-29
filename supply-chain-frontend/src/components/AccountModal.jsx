import { useEffect, useState } from 'react'
import { Users as UsersApi, errMsg, msgOf } from '../api/client.js'
import { useAuth } from '../context/AuthContext.jsx'
import { useToast } from './Toast.jsx'
import { Modal, Button, Field, Input, RoleBadge, KV, dtTime } from './ui.jsx'

// Partial update: only the fields that were changed are sent.
function changedProfileFields(profile, user) {
  const body = {}
  const fullName = profile.fullName.trim()
  const email = profile.email.trim()
  if (fullName !== (user?.fullName || '')) body.fullName = fullName
  if (email !== (user?.email || '')) body.email = email
  return body
}

/** Self-service profile: PUT /api/users/{id} (fullName, email) and PUT /api/users/{id}/password. */
export default function AccountModal({ open, onClose }) {
  const { user, username, roles, updateUser } = useAuth()
  const toast = useToast()
  const [tab, setTab] = useState('profile')
  const [profile, setProfile] = useState({ fullName: '', email: '' })
  const [passwordForm, setPasswordForm] = useState({ oldpassword: '', newpassword: '', confirm: '' })
  const [busy, setBusy] = useState(false)
  const id = user?.id || username

  // Every time the dialog opens: show the profile tab with the current values and empty password fields.
  useEffect(() => {
    if (!open) return
    setTab('profile')
    setProfile({ fullName: user?.fullName || '', email: user?.email || '' })
    setPasswordForm({ oldpassword: '', newpassword: '', confirm: '' })
  }, [open]) // eslint-disable-line react-hooks/exhaustive-deps

  const setProfileField = (name, value) => setProfile({ ...profile, [name]: value })
  const setPasswordField = (name, value) => setPasswordForm({ ...passwordForm, [name]: value })

  const saveProfile = async (event) => {
    event?.preventDefault()
    if (!profile.fullName.trim()) {
      toast.error('Full name is required')
      return
    }
    if (!profile.email.trim()) {
      toast.error('Email is required')
      return
    }
    const body = changedProfileFields(profile, user)
    if (Object.keys(body).length === 0) {
      toast.info('No changes to save')
      onClose()
      return
    }
    setBusy(true)
    try {
      const response = await UsersApi.update(id, body)
      // The answer is {user}, the user itself, or only a message.
      let savedUser = null
      if (response?.user != null) {
        savedUser = response.user
      } else if (response?.id) {
        savedUser = response
      }
      updateUser(savedUser || body)
      toast.success('Profile updated', msgOf(response))
      onClose()
    } catch (error) {
      toast.error('Update failed', errMsg(error))
    } finally {
      setBusy(false)
    }
  }

  const savePassword = async (event) => {
    event?.preventDefault()
    const oldPassword = passwordForm.oldpassword
    const newPassword = passwordForm.newpassword
    if (!oldPassword) {
      toast.error('Enter your current password')
      return
    }
    if (newPassword.length < 8 || newPassword.length > 72) {
      toast.error('New password must be 8–72 characters')
      return
    }
    if (newPassword !== passwordForm.confirm) {
      toast.error('Passwords do not match')
      return
    }
    setBusy(true)
    try {
      const response = await UsersApi.changePassword(id, oldPassword, newPassword)
      toast.success('Password changed', msgOf(response))
      onClose()
    } catch (error) {
      toast.error('Password change failed', errMsg(error))
    } finally {
      setBusy(false)
    }
  }

  const footer = (
    <>
      <Button onClick={onClose} disabled={busy}>Close</Button>
      {tab === 'profile' ? (
        <Button variant="primary" onClick={saveProfile} disabled={busy}>
          {busy ? 'Saving…' : 'Save profile'}
        </Button>
      ) : (
        <Button variant="primary" onClick={savePassword} disabled={busy}>
          {busy ? 'Saving…' : 'Change password'}
        </Button>
      )}
    </>
  )

  return (
    <Modal open={open} onClose={onClose} title="My account" footer={footer}>
      <div className="kpi-inline" style={{ marginBottom: 18 }}>
        <KV label="Username">@{id}</KV>
        <KV label="Role">
          <span className="row" style={{ gap: 4, flexWrap: 'wrap' }}>
            {roles.map((role) => <RoleBadge key={role} role={role} />)}
          </span>
        </KV>
        {user?.lastLoginAt && <KV label="Last login">{dtTime(user.lastLoginAt)}</KV>}
      </div>
      <div className="tabs">
        <button className={tab === 'profile' ? 'active' : ''} onClick={() => setTab('profile')}>
          Profile
        </button>
        <button className={tab === 'password' ? 'active' : ''} onClick={() => setTab('password')}>
          Password
        </button>
      </div>
      {tab === 'profile' ? (
        <form onSubmit={saveProfile}>
          <Field label="Full name">
            <Input
              value={profile.fullName}
              onChange={(e) => setProfileField('fullName', e.target.value)}
            />
          </Field>
          <Field label="Email">
            <Input
              type="email"
              value={profile.email}
              onChange={(e) => setProfileField('email', e.target.value)}
              required
            />
          </Field>
        </form>
      ) : (
        <form onSubmit={savePassword}>
          <Field label="Current password">
            <Input
              type="password"
              autoComplete="current-password"
              value={passwordForm.oldpassword}
              onChange={(e) => setPasswordField('oldpassword', e.target.value)}
              required
            />
          </Field>
          <div className="form-grid">
            <Field label="New password" hint="min 8 chars">
              <Input
                type="password"
                autoComplete="new-password"
                value={passwordForm.newpassword}
                onChange={(e) => setPasswordField('newpassword', e.target.value)}
                required
              />
            </Field>
            <Field label="Confirm">
              <Input
                type="password"
                autoComplete="new-password"
                value={passwordForm.confirm}
                onChange={(e) => setPasswordField('confirm', e.target.value)}
                required
              />
            </Field>
          </div>
        </form>
      )}
    </Modal>
  )
}
