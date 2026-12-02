/**
 * Copy text to the clipboard as reliably as the browser allows.
 *
 * `navigator.clipboard` only exists in secure contexts (HTTPS or localhost), so a
 * Hamilcar instance opened over plain HTTP on a LAN address has no async clipboard.
 * The hidden-textarea + execCommand path covers those pages and browsers that deny
 * the async API; it must run inside the click handler (user activation).
 */
export async function copyText(text: string): Promise<boolean> {
  if (window.isSecureContext && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text)
      return true
    } catch {
      // Permission/focus errors: fall through to the legacy path.
    }
  }
  return copyWithExecCommand(text)
}

function copyWithExecCommand(text: string): boolean {
  const area = document.createElement('textarea')
  area.value = text
  area.setAttribute('readonly', '')
  area.style.position = 'fixed'
  area.style.top = '-1000px'
  area.style.opacity = '0'
  document.body.appendChild(area)

  const selection = window.getSelection()
  const previousRange = selection && selection.rangeCount > 0 ? selection.getRangeAt(0) : null

  let ok = false
  try {
    area.select()
    area.setSelectionRange(0, text.length)
    ok = document.execCommand('copy')
  } catch {
    ok = false
  } finally {
    document.body.removeChild(area)
    if (previousRange && selection) {
      selection.removeAllRanges()
      selection.addRange(previousRange)
    }
  }
  return ok
}

/** Select an element's text so the user can finish with Ctrl+C / Cmd+C. */
export function selectElementText(element: Element | null): void {
  if (!element) return
  const range = document.createRange()
  range.selectNodeContents(element)
  const selection = window.getSelection()
  selection?.removeAllRanges()
  selection?.addRange(range)
}
