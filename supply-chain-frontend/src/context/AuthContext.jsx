import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react'
import { Auth, setAuthToken, setUnauthorizedHandler } from '../api/client.js'
import { allows } from '../auth/roles.js'
import { useToast } from '../components/Toast.jsx'

const AuthContext = createContext(null)
const TOKEN_KEY = 'scm_token'
const USER_KEY = 'scm_user'
// Just under the longest delay setTimeout can handle (about 24.8 days).
const MAX_TIMEOUT_MS = 2147483000

/** Reads the claims (exp, sub, roles, ...) from a JWT, or null. The backend checks the signature. */
export function decodeJwt(token) {
  try {
    // A JWT is "header.payload.signature"; the payload is JSON in base64url.
    const payload = String(token).split('.')[1]
    if (!payload) return null
    // base64url -> base64: swap the two special characters and pad with "=" to a multiple of 4.
    const paddedLength = Math.ceil(payload.length / 4) * 4
    const base64 = payload.replace(/-/g, '+').replace(/_/g, '/').padEnd(paddedLength, '=')
    // Read the decoded bytes as UTF-8, so letters with accents come out right.
    const bytes = Uint8Array.from(atob(base64), (char) => char.charCodeAt(0))
    const json = new TextDecoder().decode(bytes)
    return JSON.parse(json)
  } catch {
    return null
  }
}

/** exp is the expiry time in seconds; a token without exp is never treated as expired. */
function isExpired(claims) {
  if (!claims?.exp) return false
  return claims.exp * 1000 <= Date.now()
}

// The session is kept in localStorage so a page reload does not sign the user out.
const store = {
  // Returns { token, user, claims } for a usable stored session, otherwise null.
  read() {
    try {
      const token = localStorage.getItem(TOKEN_KEY)
      if (!token) {
        // No token, no session: remove a leftover user entry.
        localStorage.removeItem(USER_KEY)
        return null
      }
      const claims = decodeJwt(token)
      if (!claims || isExpired(claims)) {
        store.clear()
        return null
      }
      // A broken user entry must not sign the user out.
      let user = null
      try {
        user = JSON.parse(localStorage.getItem(USER_KEY) || 'null')
      } catch {
        user = null
      }
      return { token, user, claims }
    } catch {
      // storage unavailable
      return null
    }
  },
  write(token, user) {
    try {
      localStorage.setItem(TOKEN_KEY, token)
      localStorage.setItem(USER_KEY, JSON.stringify(user || null))
    } catch {
      // storage unavailable (private mode) – session lives in memory only
    }
  },
  writeUser(user) {
    try {
      localStorage.setItem(USER_KEY, JSON.stringify(user || null))
    } catch {
      // storage unavailable
    }
  },
  clear() {
    try {
      localStorage.removeItem(TOKEN_KEY)
      localStorage.removeItem(USER_KEY)
    } catch {
      // storage unavailable
    }
  },
}

/** Roles as a clean list such as ['ADMIN']: the token's roles, else the stored profile's role. */
function normalizeRoles(claims, user) {
  let roles = claims?.roles
  // The claim may be one comma-separated string.
  if (typeof roles === 'string') {
    roles = roles.split(',')
  }
  if (!Array.isArray(roles) || roles.length === 0) {
    roles = user?.role ? [user.role] : []
  }
  // "role_admin " -> "ADMIN"
  const names = roles.map((role) => String(role).trim().toUpperCase().replace(/^ROLE_/, ''))
  return names.filter((name) => name !== '')
}

export function AuthProvider({ children }) {
  const toast = useToast()
  // Read synchronously so the token is attached before any child effect fires a request.
  const [session, setSession] = useState(() => {
    const stored = store.read()
    setAuthToken(stored?.token)
    return stored
  })
  // True once the "Session expired" toast was shown, so it is not shown again and again.
  const expiredNoticeShown = useRef(false)
  // The newest token. logout() is created only once, so it reads the token from here.
  const tokenRef = useRef(session?.token)
  tokenRef.current = session?.token

  const clearSession = useCallback(() => {
    setAuthToken(null)
    store.clear()
    setSession(null)
  }, [])

  // Called on a 401 answer and when the token runs out. Protected in App.jsx then redirects to /login.
  const expire = useCallback(() => {
    clearSession()
    if (!expiredNoticeShown.current) {
      expiredNoticeShown.current = true
      toast.info('Session expired', 'Please sign in again.')
    }
  }, [clearSession, toast])

  useEffect(() => {
    setUnauthorizedHandler(expire)
    return () => setUnauthorizedHandler(null)
  }, [expire])

  // Keep tabs in sync: signing in or out in another tab updates this one.
  useEffect(() => {
    const onStorage = (event) => {
      // Only react to the token key (a null key means the whole storage was cleared).
      if (event.key !== TOKEN_KEY && event.key !== null) return
      const stored = store.read()
      setAuthToken(stored?.token)
      setSession(stored)
    }
    window.addEventListener('storage', onStorage)
    return () => window.removeEventListener('storage', onStorage)
  }, [])

  // Sign out when the token expires, or after MAX_TIMEOUT_MS if that comes first.
  useEffect(() => {
    if (!session?.claims?.exp) return undefined
    const msUntilExpiry = session.claims.exp * 1000 - Date.now()
    if (msUntilExpiry <= 0) {
      expire()
      return undefined
    }
    const timer = setTimeout(expire, Math.min(msUntilExpiry, MAX_TIMEOUT_MS))
    return () => clearTimeout(timer)
  }, [session?.claims?.exp, expire])

  // Refresh the profile for every new token (page load, sign-in, sign-in in another tab).
  const token = session?.token
  useEffect(() => {
    if (!token) return undefined
    // Set to false when the token changes or the app unmounts; a late answer is then ignored.
    let alive = true
    Auth.me()
      .then((data) => {
        // The answer is either { user } or the user itself.
        const freshUser = data?.user ?? data
        if (!alive) return
        const isUser = freshUser && typeof freshUser === 'object' && freshUser.id
        if (!isUser) return
        setSession((current) => {
          // Leave the session alone if it was cleared or replaced in the meantime.
          if (!current || current.token !== token) return current
          return { ...current, user: { ...current.user, ...freshUser } }
        })
        store.writeUser(freshUser)
      })
      .catch(() => {
        // 401 handled by the interceptor; other failures keep the cached profile
      })
    return () => {
      alive = false
    }
  }, [token])

  // Starts a session from the login/signup response. Returns the user; throws without a valid token.
  const login = useCallback((response) => {
    const newToken = response?.token
    const claims = decodeJwt(newToken)
    if (!newToken || !claims) throw new Error('The server did not return a valid token')
    // "sub" in the token is the username.
    const user = response.user || { id: claims.sub }
    setAuthToken(newToken)
    store.write(newToken, user)
    expiredNoticeShown.current = false
    setSession({ token: newToken, user, claims })
    return user
  }, [])

  // Sign out here at once, then tell the backend. If that call fails, the user is still signed out.
  const logout = useCallback(() => {
    const oldToken = tokenRef.current
    clearSession()
    if (oldToken) {
      Auth.logout(oldToken).catch(() => {
        // nothing to do
      })
    }
  }, [clearSession])

  // Merges changed profile fields (for example a new full name) into the signed-in user.
  const updateUser = useCallback((patch) => {
    setSession((current) => {
      if (!current) return current
      const user = { ...current.user, ...patch }
      store.writeUser(user)
      return { ...current, user }
    })
  }, [])

  // Everything the pages get from useAuth().
  const value = useMemo(() => {
    const user = session?.user || null
    const roles = session ? normalizeRoles(session.claims, user) : []
    const username = session?.claims?.sub || user?.id || null
    let currentUser = null
    if (session) {
      currentUser = { ...user, id: user?.id || username }
    }
    return {
      // Always true: the session is ready from the first render. App.jsx still checks it.
      ready: true,
      token: session?.token || null,
      user: currentUser,
      username,
      roles,
      // user?.role again, for a token whose roles are present but blank.
      primaryRole: roles[0] || user?.role || null,
      can: (rule) => allows(roles, rule),
      hasRole: (...wanted) => roles.some((role) => wanted.includes(role)),
      login,
      logout,
      updateUser,
    }
  }, [session, login, logout, updateUser])

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth() {
  return useContext(AuthContext)
}
