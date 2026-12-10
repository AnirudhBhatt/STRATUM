import { createContext, useCallback, useContext, useMemo, useRef, useState, type ReactNode } from 'react';
import { AnimatePresence, motion } from 'motion/react';
import { AlertTriangle, CheckCircle2, Info, X, XCircle } from 'lucide-react';
import { cn } from '@/lib/cn';

type ToastTone = 'info' | 'success' | 'warning' | 'danger';

export interface ToastInput {
  title: string;
  description?: ReactNode;
  tone?: ToastTone;
  /** Milliseconds; 0 keeps it until dismissed. Errors default to staying. */
  duration?: number;
}

interface ToastEntry extends Required<Omit<ToastInput, 'description'>> {
  id: number;
  description?: ReactNode;
}

const ToastContext = createContext<((toast: ToastInput) => void) | null>(null);

const icons = { info: Info, success: CheckCircle2, warning: AlertTriangle, danger: XCircle };
const iconTone = { info: 'text-accent', success: 'text-success', warning: 'text-warning', danger: 'text-danger' };

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<ToastEntry[]>([]);
  const nextId = useRef(1);

  const dismiss = useCallback((id: number) => setToasts((all) => all.filter((t) => t.id !== id)), []);

  const push = useCallback(
    (input: ToastInput) => {
      const tone = input.tone ?? 'info';
      const entry: ToastEntry = {
        id: nextId.current++,
        title: input.title,
        description: input.description,
        tone,
        duration: input.duration ?? (tone === 'danger' ? 0 : 5000),
      };
      setToasts((all) => [...all.slice(-3), entry]);
      if (entry.duration > 0) window.setTimeout(() => dismiss(entry.id), entry.duration);
    },
    [dismiss],
  );

  const value = useMemo(() => push, [push]);

  return (
    <ToastContext.Provider value={value}>
      {children}
      <ol aria-live="polite" aria-label="Notifications" className="pointer-events-none fixed right-4 bottom-4 z-[60] flex w-80 flex-col gap-2">
        <AnimatePresence initial={false}>
          {toasts.map((toast) => {
            const Icon = icons[toast.tone];
            return (
              <motion.li
                key={toast.id}
                layout
                role={toast.tone === 'danger' ? 'alert' : 'status'}
                initial={{ opacity: 0, y: 8 }}
                animate={{ opacity: 1, y: 0 }}
                exit={{ opacity: 0, x: 16 }}
                transition={{ duration: 0.2, ease: [0.22, 1, 0.36, 1] }}
                className="glass pointer-events-auto flex gap-3 rounded-panel border border-border-strong p-3 shadow-raised"
              >
                <Icon aria-hidden className={cn('mt-0.5 size-4 shrink-0', iconTone[toast.tone])} />
                <div className="min-w-0 flex-1">
                  <p className="text-callout text-primary">{toast.title}</p>
                  {toast.description && <p className="mt-0.5 text-caption text-secondary">{toast.description}</p>}
                </div>
                <button type="button" aria-label="Dismiss" onClick={() => dismiss(toast.id)} className="self-start text-tertiary hover:text-primary">
                  <X aria-hidden className="size-3.5" />
                </button>
              </motion.li>
            );
          })}
        </AnimatePresence>
      </ol>
    </ToastContext.Provider>
  );
}

export function useToast(): (toast: ToastInput) => void {
  const context = useContext(ToastContext);
  if (!context) throw new Error('useToast must be used inside <ToastProvider>');
  return context;
}
