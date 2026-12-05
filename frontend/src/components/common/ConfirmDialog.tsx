import { createContext, useCallback, useContext, useRef, useState, type ReactNode } from 'react'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogFooter } from '@/components/ui/overlays'

interface ConfirmOptions {
  title: string
  description?: ReactNode
  confirmLabel?: string
  destructive?: boolean
}
type ConfirmFn = (o: ConfirmOptions) => Promise<boolean>
const Ctx = createContext<ConfirmFn | null>(null)

/** `const confirm = useConfirm(); if (await confirm({...})) ...` */
export function ConfirmProvider({ children }: { children: ReactNode }) {
  const [opts, setOpts] = useState<ConfirmOptions | null>(null)
  const resolver = useRef<((v: boolean) => void) | null>(null)

  const confirm = useCallback<ConfirmFn>((o) => new Promise<boolean>((resolve) => { resolver.current = resolve; setOpts(o) }), [])
  const close = (v: boolean) => { resolver.current?.(v); resolver.current = null; setOpts(null) }

  return (
    <Ctx.Provider value={confirm}>
      {children}
      <Dialog open={!!opts} onOpenChange={(o) => { if (!o) close(false) }}>
        {opts && (
          <DialogContent title={opts.title} description={opts.description} className="max-w-md">
            <DialogFooter className="mt-2">
              <Button variant="outline" onClick={() => close(false)}>Cancel</Button>
              <Button variant={opts.destructive ? 'destructive' : 'default'} onClick={() => close(true)} autoFocus>{opts.confirmLabel ?? 'Confirm'}</Button>
            </DialogFooter>
          </DialogContent>
        )}
      </Dialog>
    </Ctx.Provider>
  )
}

export function useConfirm(): ConfirmFn {
  const ctx = useContext(Ctx)
  if (!ctx) throw new Error('useConfirm must be used inside ConfirmProvider')
  return ctx
}
