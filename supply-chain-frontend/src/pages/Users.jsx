import { useEffect, useState } from 'react'
import {
  Plus, Search, Trash2, KeyRound, Users as UsersIcon, Mail, Pencil, UserCog, UserCheck, UserX, RefreshCw,
} from 'lucide-react'
import { Users as Api, Suppliers as SuppliersApi, errMsg, msgOf } from '../api/client.js'
import { useToast } from '../components/Toast.jsx'
import { useAuth } from '../context/AuthContext.jsx'
import { AUTHZ, ROLES, roleLabel } from '../auth/roles.js'
import { useClampPage, useDebounced, useLoader } from '../hooks.js'
import {
  Button, Card, Table, Modal, ConfirmDialog, Field, Input, Select, Pager,
  Loading, EmptyState, LoadError, Badge, RoleBadge, initials, dt, dtTime,
} from '../components/ui.jsx'

const PAGE_SIZE = 15
const EMPTY_USER = { id: '', fullName: '', email: '', password: '', role: 'CUSTOMER', supplierId: '' }
const COLUMNS = [
  { label: 'User' },
  { label: 'Email' },
  { label: 'Role' },
  { label: 'Status' },
  { label: 'Last login' },
  { label: 'Created' },
  { label: '', width: 170 },
]

// Backend JSON uses isActive; tolerate Jackson's "active" spelling too.
function isActiveUser(user) {
  return (user.isActive ?? user.active) !== false
}

// Checks the "Add user" form. Returns the first problem, or '' when everything is fine.
function validateNewUser(user) {
  if (!/^[A-Za-z0-9._-]{3,50}$/.test(user.id.trim())) {
    return 'Username: 3–50 letters, digits, . _ or -'
  }
  if (!user.fullName.trim()) {
    return 'Full name is required'
  }
  if (!user.email.trim()) {
    return 'Email is required'
  }
  if ((user.password || '').length < 8 || user.password.length > 72) {
    return 'Password must be 8–72 characters'
  }
  return ''
}

// Checks the "Edit user" form. Returns the first problem, or '' when everything is fine.
function validateEditedUser(user) {
  if (!user.fullName.trim()) {
    return 'Full name is required'
  }
  if (!user.email.trim()) {
    return 'Email is required'
  }
  return ''
}

// Body of POST /api/users.
function buildCreateBody(user) {
  const body = {
    id: user.id.trim(),
    fullName: user.fullName.trim(),
    email: user.email.trim(),
    password: user.password,
    role: user.role,
  }
  // The supplier link is only valid for SUPPLIER accounts.
  if (user.role === 'SUPPLIER' && user.supplierId) {
    body.supplierId = user.supplierId
  }
  return body
}

// Body of PUT /api/users/{id}. Partial update: only the fields that changed are sent.
function buildUpdateBody(user, original, isAdmin) {
  const body = {}
  if (user.fullName.trim() !== original.fullName) {
    body.fullName = user.fullName.trim()
  }
  if (user.email.trim() !== original.email) {
    body.email = user.email.trim()
  }
  if (isAdmin && user.role === 'SUPPLIER' && (user.supplierId || '') !== original.supplierId) {
    body.supplierId = user.supplierId || ''
  }
  return body
}

export default function Users() {
  const toast = useToast()
  const { username, can, updateUser } = useAuth()
  const isAdmin = can(AUTHZ.ADMIN)
  const [searchText, setSearchText] = useState('')
  const search = useDebounced(searchText.trim(), 350)
  const [roleFilter, setRoleFilter] = useState('')
  const [page, setPage] = useState(0)
  const [form, setForm] = useState(null) // {mode:'create'|'edit', data, original}
  const [roleEdit, setRoleEdit] = useState(null) // {id, role, current}
  const [passwordForm, setPasswordForm] = useState(null) // {id, self, oldpassword, newpassword, confirm}
  const [userToDelete, setUserToDelete] = useState(null)
  const [busy, setBusy] = useState(false)
  const [busyUserId, setBusyUserId] = useState(null) // row whose status is being changed
  const [suppliers, setSuppliers] = useState(null) // for linking SUPPLIER accounts (admin only)

  const { data, loading, error, reload } = useLoader(
    () => Api.list({ role: roleFilter, search, page, size: PAGE_SIZE }),
    [roleFilter, search, page],
    { onError: (err) => toast.error('Failed to load users', errMsg(err)) },
  )
  useClampPage(data, page, setPage)
  const items = data?.items || []

  // A SUPPLIER account can be linked to its supplier record (admin only); load the list on demand.
  const needSuppliers = isAdmin && form?.data.role === 'SUPPLIER'
  useEffect(() => {
    if (!needSuppliers || suppliers) return
    SuppliersApi.list()
      .then((list) => setSuppliers(list))
      .catch(() => setSuppliers([]))
  }, [needSuppliers, suppliers])

  // Changing the search text or the role filter always goes back to the first page.
  const changeSearch = (event) => {
    setSearchText(event.target.value)
    setPage(0)
  }
  const changeRoleFilter = (event) => {
    setRoleFilter(event.target.value)
    setPage(0)
  }

  // Runs one save / delete call: shows the result as a toast, then reloads the list.
  const run = async (action, successTitle, afterSuccess) => {
    setBusy(true)
    try {
      const response = await action()
      // Some endpoints answer {message}, others the plain User JSON.
      const fallbackText = response?.id ? `@${response.id}` : ''
      toast.success(successTitle, msgOf(response, fallbackText))
      afterSuccess?.()
      reload()
    } catch (err) {
      toast.error('Action failed', errMsg(err))
    } finally {
      setBusy(false)
    }
  }

  const openCreate = () => setForm({ mode: 'create', data: { ...EMPTY_USER } })

  const openEdit = (user) => {
    const fullName = user.fullName || ''
    const email = user.email || ''
    const supplierId = user.supplierId || ''
    setForm({
      mode: 'edit',
      // The values before editing, to find out later which fields were changed.
      original: { fullName, email, supplierId },
      data: { id: user.id, role: user.role, fullName, email, supplierId },
    })
  }

  const closeForm = () => setForm(null)

  // Changes one or more fields of the user in the add / edit dialog.
  const setFormData = (patch) => {
    setForm((current) => ({ ...current, data: { ...current.data, ...patch } }))
  }

  const createUser = () => {
    const user = form.data
    const problem = validateNewUser(user)
    if (problem) {
      toast.error(problem)
      return
    }
    const body = buildCreateBody(user)
    run(() => Api.create(body), 'User created', closeForm)
  }

  const saveEditedUser = () => {
    const user = form.data
    const problem = validateEditedUser(user)
    if (problem) {
      toast.error(problem)
      return
    }
    const body = buildUpdateBody(user, form.original, isAdmin)
    if (Object.keys(body).length === 0) {
      toast.info('No changes to save')
      setForm(null)
      return
    }
    run(() => Api.update(user.id, body), 'User updated', () => {
      setForm(null)
      // Editing your own account also updates the name shown in the top bar.
      if (user.id === username) updateUser(body)
    })
  }

  const saveUser = (event) => {
    event?.preventDefault()
    if (form.mode === 'create') {
      createUser()
    } else {
      saveEditedUser()
    }
  }

  const openRoleEdit = (user) => {
    setRoleEdit({ id: user.id, role: user.role || 'CUSTOMER', current: user.role })
  }
  const closeRoleEdit = () => setRoleEdit(null)

  const saveRole = () => {
    run(() => Api.setRole(roleEdit.id, roleEdit.role), 'Role changed', closeRoleEdit)
  }

  const toggleActive = async (user) => {
    const wasActive = isActiveUser(user)
    setBusyUserId(user.id)
    try {
      const response = await Api.setStatus(user.id, !wasActive)
      toast.success(wasActive ? 'User deactivated' : 'User activated', msgOf(response))
      reload()
    } catch (err) {
      toast.error('Status change failed', errMsg(err))
    } finally {
      setBusyUserId(null)
    }
  }

  const openPasswordForm = (user, isSelf) => {
    setPasswordForm({ id: user.id, self: isSelf, oldpassword: '', newpassword: '', confirm: '' })
  }
  const closePasswordForm = () => setPasswordForm(null)
  const setPasswordField = (name, value) => setPasswordForm({ ...passwordForm, [name]: value })

  const savePassword = (event) => {
    event?.preventDefault()
    const newPassword = passwordForm.newpassword
    if ((newPassword || '').length < 8 || newPassword.length > 72) {
      toast.error('Password must be 8–72 characters')
      return
    }
    if (newPassword !== passwordForm.confirm) {
      toast.error('Passwords do not match')
      return
    }
    // Admin reset: no old password needed.
    const oldPassword = passwordForm.self ? passwordForm.oldpassword : ''
    run(
      () => Api.changePassword(passwordForm.id, oldPassword, newPassword),
      'Password updated',
      closePasswordForm,
    )
  }

  const confirmDelete = () => {
    run(() => Api.remove(userToDelete.id), 'User deleted', () => setUserToDelete(null))
  }

  const renderRow = (user) => {
    const isSelf = user.id === username
    const active = isActiveUser(user)
    return (
      <tr key={user.id}>
        <td>
          <div className="row" style={{ gap: 11 }}>
            <div className="avatar" style={{ width: 34, height: 34 }}>
              {initials(user.fullName || user.id)}
            </div>
            <div>
              <div className="cell-strong">
                {user.fullName || user.id}{' '}
                {isSelf && <span className="faint" style={{ fontWeight: 400, fontSize: 11.5 }}>(you)</span>}
              </div>
              <div className="cell-sub">@{user.id}</div>
            </div>
          </div>
        </td>
        <td>
          <span className="row faint" style={{ gap: 5, fontSize: 12.5 }}>
            {user.email ? <><Mail size={13} />{user.email}</> : '—'}
          </span>
        </td>
        <td>
          <RoleBadge role={user.role} />
          {user.role === 'SUPPLIER' && (
            <div className="cell-sub" title="Linked supplier record">
              {user.supplierId ? `→ ${user.supplierId}` : 'not linked to a supplier'}
            </div>
          )}
        </td>
        <td>
          {active ? <Badge tone="success" dot>Active</Badge> : <Badge tone="neutral" dot>Inactive</Badge>}
        </td>
        <td className="faint" style={{ fontSize: 12.5 }}>{dtTime(user.lastLoginAt)}</td>
        <td className="faint" style={{ fontSize: 12.5 }}>{dt(user.createdAt)}</td>
        <td>
          <div className="row" style={{ justifyContent: 'flex-end', gap: 2 }}>
            {(isAdmin || isSelf) && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title="Edit"
                onClick={() => openEdit(user)}
              >
                <Pencil size={15} />
              </Button>
            )}
            {isAdmin && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title="Change role"
                disabled={isSelf}
                onClick={() => openRoleEdit(user)}
              >
                <UserCog size={15} />
              </Button>
            )}
            {isAdmin && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title={active ? 'Deactivate' : 'Activate'}
                disabled={isSelf || busyUserId === user.id}
                onClick={() => toggleActive(user)}
                style={{ color: active ? 'var(--warning)' : 'var(--success)' }}
              >
                {active ? <UserX size={15} /> : <UserCheck size={15} />}
              </Button>
            )}
            {(isAdmin || isSelf) && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title={isSelf ? 'Change password' : 'Reset password'}
                onClick={() => openPasswordForm(user, isSelf)}
              >
                <KeyRound size={15} />
              </Button>
            )}
            {isAdmin && (
              <Button
                variant="ghost"
                size="sm"
                className="btn-icon"
                title={isSelf ? 'You cannot delete yourself' : 'Delete'}
                onClick={() => setUserToDelete(user)}
                style={{ color: 'var(--danger)' }}
                disabled={isSelf}
              >
                <Trash2 size={15} />
              </Button>
            )}
          </div>
        </td>
      </tr>
    )
  }

  const renderList = () => {
    if (loading && (!data || error)) {
      return <Loading label="Loading users…" />
    }
    if (error) {
      return <LoadError error={error} onRetry={reload} what="users" />
    }
    if (items.length === 0) {
      return (
        <EmptyState
          icon={UsersIcon}
          title="No users found"
          message={search || roleFilter ? 'Try adjusting filters.' : 'No accounts yet.'}
        />
      )
    }
    return (
      <>
        <Table columns={COLUMNS}>
          {items.map((user) => renderRow(user))}
        </Table>
        <Pager
          page={page}
          totalPages={data?.totalPages}
          totalElements={data?.totalElements}
          onPage={setPage}
          disabled={loading}
        />
      </>
    )
  }

  // The fields of the add / edit dialog. Only called while `form` is set.
  const renderUserForm = () => {
    const user = form.data
    const isCreate = form.mode === 'create'
    // A linked supplier that is missing from the loaded list still gets an option of its own.
    const linkedSupplierMissing = user.supplierId && suppliers
      && !suppliers.some((supplier) => supplier.id === user.supplierId)
    return (
      <form onSubmit={saveUser}>
        <div className="form-grid">
          {isCreate && (
            <Field label="Username" hint="unique">
              <Input
                autoFocus
                value={user.id}
                onChange={(e) => setFormData({ id: e.target.value })}
                required
              />
            </Field>
          )}
          <Field label="Full name" full={form.mode === 'edit'}>
            <Input
              value={user.fullName}
              onChange={(e) => setFormData({ fullName: e.target.value })}
              required
            />
          </Field>
          <Field label="Email" full>
            <Input
              type="email"
              value={user.email}
              onChange={(e) => setFormData({ email: e.target.value })}
              required
            />
          </Field>
          {isCreate && (
            <>
              <Field label="Password" hint="min 8 chars">
                <Input
                  type="password"
                  autoComplete="new-password"
                  value={user.password}
                  onChange={(e) => setFormData({ password: e.target.value })}
                  required
                />
              </Field>
              <Field label="Role">
                <Select
                  value={user.role}
                  onChange={(e) => setFormData({ role: e.target.value, supplierId: '' })}
                >
                  {ROLES.map((role) => <option key={role} value={role}>{roleLabel(role)}</option>)}
                </Select>
              </Field>
            </>
          )}
          {isAdmin && user.role === 'SUPPLIER' && (
            <Field label="Linked supplier" hint="the supplier record this account belongs to" full>
              <Select
                value={user.supplierId || ''}
                onChange={(e) => setFormData({ supplierId: e.target.value })}
              >
                <option value="">— not linked —</option>
                {(suppliers || []).map((supplier) => (
                  <option key={supplier.id} value={supplier.id}>{supplier.name} ({supplier.id})</option>
                ))}
                {linkedSupplierMissing && <option value={user.supplierId}>{user.supplierId}</option>}
              </Select>
            </Field>
          )}
        </div>
        {form.mode === 'edit' && isAdmin && (
          <p className="faint" style={{ fontSize: 12, margin: 0 }}>
            Use the role and status actions in the table to change access.
          </p>
        )}
      </form>
    )
  }

  let saveUserLabel = 'Save changes'
  if (form?.mode === 'create') saveUserLabel = 'Create user'
  if (busy) saveUserLabel = 'Saving…'

  const userFormFooter = (
    <>
      <Button onClick={closeForm} disabled={busy}>Cancel</Button>
      <Button variant="primary" onClick={saveUser} disabled={busy}>{saveUserLabel}</Button>
    </>
  )

  const roleFooter = (
    <>
      <Button onClick={closeRoleEdit} disabled={busy}>Cancel</Button>
      <Button variant="primary" onClick={saveRole} disabled={busy || roleEdit?.role === roleEdit?.current}>
        {busy ? 'Saving…' : 'Change role'}
      </Button>
    </>
  )

  let passwordTitle = ''
  if (passwordForm) {
    const action = passwordForm.self ? 'Change' : 'Reset'
    passwordTitle = `${action} password · @${passwordForm.id}`
  }

  const passwordFooter = (
    <>
      <Button onClick={closePasswordForm} disabled={busy}>Cancel</Button>
      <Button variant="primary" onClick={savePassword} disabled={busy}>
        {busy ? 'Saving…' : 'Update password'}
      </Button>
    </>
  )

  return (
    <>
      <div className="page-head">
        <div>
          <h2>Users</h2>
          <p>
            {data ? `${data.totalElements} user accounts` : 'User accounts'}
            {!isAdmin && ' · read-only (admin manages accounts)'}
          </p>
        </div>
        <div className="row">
          <Button icon={RefreshCw} onClick={reload} disabled={loading}>Refresh</Button>
          {isAdmin && <Button variant="primary" icon={Plus} onClick={openCreate}>Add user</Button>}
        </div>
      </div>

      <div className="toolbar">
        <div className="search">
          <Search size={16} />
          <input placeholder="Search name, username or email…" value={searchText} onChange={changeSearch} />
        </div>
        <Select value={roleFilter} onChange={changeRoleFilter} style={{ maxWidth: 210 }}>
          <option value="">All roles</option>
          {ROLES.map((role) => <option key={role} value={role}>{roleLabel(role)}</option>)}
        </Select>
      </div>

      <Card noBody>{renderList()}</Card>

      {/* Create / edit user */}
      <Modal
        open={!!form}
        onClose={closeForm}
        title={form?.mode === 'create' ? 'Add user' : `Edit · @${form?.data.id}`}
        footer={userFormFooter}
      >
        {form && renderUserForm()}
      </Modal>

      {/* Change role */}
      <Modal
        open={!!roleEdit}
        onClose={closeRoleEdit}
        title={roleEdit ? `Change role · @${roleEdit.id}` : ''}
        footer={roleFooter}
      >
        {roleEdit && (
          <Field label="New role" hint={`currently ${roleLabel(roleEdit.current)}`}>
            <Select
              value={roleEdit.role}
              onChange={(e) => setRoleEdit({ ...roleEdit, role: e.target.value })}
            >
              {ROLES.map((role) => <option key={role} value={role}>{roleLabel(role)}</option>)}
            </Select>
          </Field>
        )}
        <p className="faint" style={{ fontSize: 12, margin: 0 }}>
          The new role applies from the user's next sign-in (existing tokens keep their roles until
          they expire).
        </p>
      </Modal>

      {/* Change / reset password */}
      <Modal open={!!passwordForm} onClose={closePasswordForm} title={passwordTitle} footer={passwordFooter}>
        {passwordForm && (
          <form onSubmit={savePassword}>
            {passwordForm.self && (
              <Field label="Current password">
                <Input
                  type="password"
                  autoComplete="current-password"
                  value={passwordForm.oldpassword}
                  onChange={(e) => setPasswordField('oldpassword', e.target.value)}
                  required
                />
              </Field>
            )}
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
            {!passwordForm.self && (
              <p className="faint" style={{ fontSize: 12, margin: 0 }}>
                As an admin you can reset the password without the current one.
              </p>
            )}
          </form>
        )}
      </Modal>

      <ConfirmDialog
        open={!!userToDelete}
        onClose={() => setUserToDelete(null)}
        onConfirm={confirmDelete}
        busy={busy}
        title="Delete user"
        message={`Delete user "${userToDelete?.fullName || userToDelete?.id}"? This cannot be undone.`}
      />
    </>
  )
}
