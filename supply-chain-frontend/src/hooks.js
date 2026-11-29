import { useCallback, useEffect, useRef, useState } from 'react'
import { statusOf } from './api/client.js'

/** Value that only updates after `delay` ms without changes (search boxes). */
export function useDebounced(value, delay = 300) {
  const [debounced, setDebounced] = useState(value)
  useEffect(() => {
    // Every change restarts the timer, so only the last value gets through.
    const timer = setTimeout(() => setDebounced(value), delay)
    return () => clearTimeout(timer)
  }, [value, delay])
  return debounced
}

/**
 * Runs `fn` whenever `deps` change and keeps only the latest response
 * (older in-flight responses are ignored, so fast filter changes cannot race).
 * Returns { data, loading, error, reload, setData }.
 */
export function useLoader(fn, deps, { onError, initial } = {}) {
  const [state, setState] = useState({ data: initial, loading: true, error: null })
  // Number of the newest request. An answer is only used when it belongs to that request.
  const newestRequest = useRef(0)
  // Keep the newest `fn` and `onError` in refs, so `reload` itself never has to change.
  const fnRef = useRef(fn)
  const onErrorRef = useRef(onError)
  fnRef.current = fn
  onErrorRef.current = onError

  const reload = useCallback(async () => {
    newestRequest.current += 1
    const thisRequest = newestRequest.current
    setState((previous) => ({ ...previous, loading: true }))
    try {
      const data = await fnRef.current()
      if (thisRequest === newestRequest.current) {
        setState({ data, loading: false, error: null })
      }
    } catch (error) {
      if (thisRequest === newestRequest.current) {
        setState((previous) => ({ ...previous, loading: false, error }))
        // 401 is handled globally (session expired → /login); don't stack a second toast.
        if (statusOf(error) !== 401) {
          onErrorRef.current?.(error)
        }
      }
    }
  }, [])

  // Load on mount and again whenever one of the `deps` changes.
  useEffect(() => {
    reload()
  }, deps) // eslint-disable-line react-hooks/exhaustive-deps

  // Replace the loaded data without a request: pass the new data, or a function (oldData) => newData.
  const setData = useCallback((updater) => {
    setState((previous) => {
      let data
      if (typeof updater === 'function') {
        data = updater(previous.data)
      } else {
        data = updater
      }
      return { ...previous, data }
    })
  }, [])

  return { ...state, reload, setData }
}

/** If the current page ran past the end (e.g. its last row was deleted), step back to the last page. */
export function useClampPage(data, page, setPage) {
  useEffect(() => {
    // Nothing to do while loading, on the first page, or when the page has rows.
    if (!data || page <= 0 || data.items?.length) return
    const lastPage = Math.max(0, (data.totalPages || 0) - 1)
    if (page > lastPage) {
      setPage(lastPage)
    }
  }, [data, page, setPage])
}
