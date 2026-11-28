import { ReactNode, useEffect } from 'react'
import { createPortal } from 'react-dom'

export function Modal({ title, onClose, children, footer }: {
  title: string
  onClose: () => void
  children: ReactNode
  footer?: ReactNode
}) {
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose()
    }
    document.addEventListener('keydown', onKey)
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      document.removeEventListener('keydown', onKey)
      document.body.style.overflow = previousOverflow
    }
  }, [onClose])

  return createPortal(
    <div
      style={{
        position: 'fixed', inset: 0, background: 'rgba(15, 23, 42, .45)',
        display: 'flex', alignItems: 'flex-start', justifyContent: 'center',
        padding: '10vh 1rem', zIndex: 900, overflowY: 'auto'
      }}
      onMouseDown={event => { if (event.target === event.currentTarget) onClose() }}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby="hamilcar-modal-title"
        style={{
          width: '100%', maxWidth: 760, background: 'var(--surface)',
          border: '1px solid var(--border)', borderRadius: 12,
          boxShadow: '0 20px 50px rgba(15, 23, 42, .25)',
          padding: '1.25rem 1.5rem'
        }}
      >
        <div className="row" style={{ marginBottom: '1rem' }}>
          <h2 id="hamilcar-modal-title">{title}</h2>
          <div className="spacer" />
          <button className="ghost" onClick={onClose} aria-label="Close">✕</button>
        </div>
        <div className="col">{children}</div>
        {footer && (
          <div className="row" style={{ marginTop: '1.25rem', justifyContent: 'flex-end' }}>
            {footer}
          </div>
        )}
      </div>
    </div>,
    document.body
  )
}
