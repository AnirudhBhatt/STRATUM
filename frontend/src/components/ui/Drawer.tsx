import * as RadixDialog from '@radix-ui/react-dialog';
import { AnimatePresence, motion } from 'motion/react';
import { X } from 'lucide-react';
import type { ReactNode } from 'react';
import { IconButton } from './Button';

export interface OverlayProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description?: ReactNode;
  children: ReactNode;
  footer?: ReactNode;
}

const ease = [0.22, 1, 0.36, 1] as const;

/** Inspector drawer: 480 px from the right, glass, keeps the page in view behind it. */
export function Drawer({ open, onOpenChange, title, description, children, footer }: OverlayProps) {
  return (
    <RadixDialog.Root open={open} onOpenChange={onOpenChange}>
      <AnimatePresence>
        {open && (
          <RadixDialog.Portal forceMount>
            <RadixDialog.Overlay asChild>
              <motion.div
                className="fixed inset-0 z-40 bg-black/25"
                initial={{ opacity: 0 }}
                animate={{ opacity: 1 }}
                exit={{ opacity: 0 }}
                transition={{ duration: 0.2 }}
              />
            </RadixDialog.Overlay>
            <RadixDialog.Content asChild>
              <motion.aside
                className="glass fixed inset-y-2 right-2 z-50 flex w-[min(480px,calc(100vw-16px))] flex-col rounded-overlay border border-border-strong shadow-raised focus:outline-none"
                initial={{ x: 32, opacity: 0 }}
                animate={{ x: 0, opacity: 1 }}
                exit={{ x: 32, opacity: 0 }}
                transition={{ duration: 0.32, ease }}
              >
                <header className="flex items-start justify-between gap-4 border-b border-border px-6 py-5">
                  <div className="min-w-0">
                    <RadixDialog.Title className="text-title text-primary">{title}</RadixDialog.Title>
                    {description ? (
                      <RadixDialog.Description className="mt-1 text-callout text-secondary">{description}</RadixDialog.Description>
                    ) : (
                      <RadixDialog.Description className="sr-only">{title} details</RadixDialog.Description>
                    )}
                  </div>
                  <RadixDialog.Close asChild>
                    <IconButton label="Close">
                      <X />
                    </IconButton>
                  </RadixDialog.Close>
                </header>
                <div className="flex-1 overflow-y-auto px-6 py-5">{children}</div>
                {footer && <footer className="flex justify-end gap-2 border-t border-border px-6 py-4">{footer}</footer>}
              </motion.aside>
            </RadixDialog.Content>
          </RadixDialog.Portal>
        )}
      </AnimatePresence>
    </RadixDialog.Root>
  );
}

/** Modal dialog for confirmations and short forms. */
export function Dialog({ open, onOpenChange, title, description, children, footer }: OverlayProps) {
  return (
    <RadixDialog.Root open={open} onOpenChange={onOpenChange}>
      <AnimatePresence>
        {open && (
          <RadixDialog.Portal forceMount>
            <RadixDialog.Overlay asChild>
              <motion.div
                className="fixed inset-0 z-40 bg-black/40"
                initial={{ opacity: 0 }}
                animate={{ opacity: 1 }}
                exit={{ opacity: 0 }}
                transition={{ duration: 0.2 }}
              />
            </RadixDialog.Overlay>
            <div className="pointer-events-none fixed inset-0 z-50 grid place-items-center p-4">
              <RadixDialog.Content asChild>
                <motion.div
                  className="pointer-events-auto w-full max-w-md rounded-overlay border border-border-strong bg-surface p-6 shadow-raised focus:outline-none"
                  initial={{ opacity: 0, y: 8, scale: 0.98 }}
                  animate={{ opacity: 1, y: 0, scale: 1 }}
                  exit={{ opacity: 0, y: 4, scale: 0.98 }}
                  transition={{ duration: 0.2, ease }}
                >
                  <RadixDialog.Title className="text-headline text-primary">{title}</RadixDialog.Title>
                  {description ? (
                    <RadixDialog.Description className="mt-1.5 text-body text-secondary">{description}</RadixDialog.Description>
                  ) : (
                    <RadixDialog.Description className="sr-only">{title}</RadixDialog.Description>
                  )}
                  {children && <div className="mt-4">{children}</div>}
                  {footer && <div className="mt-6 flex justify-end gap-2">{footer}</div>}
                </motion.div>
              </RadixDialog.Content>
            </div>
          </RadixDialog.Portal>
        )}
      </AnimatePresence>
    </RadixDialog.Root>
  );
}
