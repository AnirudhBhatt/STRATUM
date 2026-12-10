import { useMemo, useState } from 'react';
import { Navigate, Outlet, useLocation, useNavigate } from 'react-router';
import * as RadixDialog from '@radix-ui/react-dialog';
import { AnimatePresence, motion, useReducedMotion } from 'motion/react';
import { LogOut, Moon, Palette, Sun } from 'lucide-react';
import { useAuth } from '@/lib/auth';
import { setTheme } from '@/lib/theme';
import { CommandPalette, type CommandItem } from '@/components/ui';
import { Sidebar } from './Sidebar';
import { TopBar } from './TopBar';
import { navigation } from './navigation';

const SIDEBAR_KEY = 'stratum.sidebar.collapsed';

function readCollapsed(): boolean {
  try {
    return localStorage.getItem(SIDEBAR_KEY) === 'true';
  } catch {
    return false;
  }
}

export function AppShell() {
  const { status, can, logout } = useAuth();
  const location = useLocation();
  const navigate = useNavigate();
  const reduceMotion = useReducedMotion();
  const [collapsed, setCollapsed] = useState(readCollapsed);
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [mobileNavOpen, setMobileNavOpen] = useState(false);

  const commands = useMemo<CommandItem[]>(
    () => [
      ...navigation
        .filter((item) => can(item.permission))
        .map((item) => ({ id: item.path, label: item.label, group: 'Go to', icon: item.icon, keywords: [item.description], run: () => navigate(item.path) })),
      { id: 'design-system', label: 'Design system', group: 'Go to', icon: Palette, run: () => navigate('/design-system') },
      { id: 'theme-dark', label: 'Use dark theme', group: 'Preferences', icon: Moon, run: () => setTheme('dark') },
      { id: 'theme-light', label: 'Use light theme', group: 'Preferences', icon: Sun, run: () => setTheme('light') },
      { id: 'sign-out', label: 'Sign out', group: 'Account', icon: LogOut, run: () => void logout() },
    ],
    [can, navigate, logout],
  );

  if (status === 'restoring') {
    return (
      <div className="grid h-full place-items-center" role="status" aria-live="polite">
        <span className="text-callout text-tertiary">Restoring session…</span>
      </div>
    );
  }
  if (status === 'anonymous') {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />;
  }

  const toggle = () =>
    setCollapsed((value) => {
      try {
        localStorage.setItem(SIDEBAR_KEY, String(!value));
      } catch {
        // ignore
      }
      return !value;
    });

  return (
    <div className="flex min-h-full">
      <a href="#main" className="sr-only z-50 rounded-control bg-accent px-3 py-2 text-white focus:not-sr-only focus:fixed focus:top-2 focus:left-2">
        Skip to content
      </a>
      <Sidebar collapsed={collapsed} onToggle={toggle} />

      <RadixDialog.Root open={mobileNavOpen} onOpenChange={setMobileNavOpen}>
        <RadixDialog.Portal>
          <RadixDialog.Overlay className="fixed inset-0 z-40 bg-black/40 md:hidden" />
          <RadixDialog.Content aria-describedby={undefined} className="fixed inset-y-0 left-0 z-50 md:hidden" onClick={() => setMobileNavOpen(false)}>
            <RadixDialog.Title className="sr-only">Navigation</RadixDialog.Title>
            <div className="[&>aside]:flex">
              <Sidebar collapsed={false} onToggle={() => setMobileNavOpen(false)} />
            </div>
          </RadixDialog.Content>
        </RadixDialog.Portal>
      </RadixDialog.Root>

      <div className="flex min-w-0 flex-1 flex-col">
        <TopBar onOpenPalette={() => setPaletteOpen(true)} onOpenMobileNav={() => setMobileNavOpen(true)} />
        <main id="main" className="mx-auto w-full max-w-[1440px] flex-1 px-4 py-8 md:px-6 xl:px-10 xl:py-10">
          <AnimatePresence mode="wait" initial={false}>
            <motion.div
              key={location.pathname}
              initial={reduceMotion ? { opacity: 0 } : { opacity: 0, y: 8 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0 }}
              transition={{ duration: reduceMotion ? 0.08 : 0.32, ease: [0.22, 1, 0.36, 1] }}
            >
              <Outlet />
            </motion.div>
          </AnimatePresence>
        </main>
      </div>
      <CommandPalette open={paletteOpen} onOpenChange={setPaletteOpen} items={commands} />
    </div>
  );
}
