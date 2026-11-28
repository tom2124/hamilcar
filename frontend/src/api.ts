const BASE = ''

/** Prefer the backend's `{"error": "..."}` message over raw JSON text. */
async function failureText(response: Response): Promise<string> {
  const text = await response.text()
  try {
    const parsed = JSON.parse(text)
    if (parsed && typeof parsed.error === 'string' && parsed.error) return parsed.error
  } catch {}
  return text || `${response.status} ${response.statusText}`
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const response = await fetch(BASE + path, {
    method,
    headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  if (!response.ok) throw new Error(await failureText(response))
  const text = await response.text()
  return (text ? JSON.parse(text) : undefined) as T
}

export const get = <T = any>(path: string): Promise<T> => request<T>('GET', path)
export const post = <T = any>(path: string, body?: unknown): Promise<T> => request<T>('POST', path, body)
export const put = <T = any>(path: string, body?: unknown): Promise<T> => request<T>('PUT', path, body)
export const del = <T = any>(path: string): Promise<T> => request<T>('DELETE', path)