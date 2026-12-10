import { Link, useLocation } from 'react-router';
import * as DropdownMenu from '@radix-ui/react-dropdown-menu';
import { ChevronRight, LogOut, Menu, Moon, Palette, Search, Sun } from 'lucide-react';
import { useAuth } from '@/lib/auth';
import { roleLabels } from '@/lib/permissions';
import { useTheme } from '@/lib/theme';
import { IconButton, Tooltip } from '@/components/ui';
import { navItemFor } from './navigation';

function initials(name: string): string {
  return name
    .split(/\s+/)
    .map((part) => part[0] ?? '')
    .join('')
    .slice(0, 2)
    .toUpperCase();
}

const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform);

export function TopBar({ onOpenPalette, onOpenMobileNav }: { onOpenPalette: () => void; onOpenMobileNav: () => void }) {
  const { user, logout } = useAuth();
  const [theme, , toggleTheme] = useTheme();
  const { pathname } = useLocation();
  const section = navItemFor(pathname);
  const sub = section && pathname !== section.path ? decodeURIComponent(pathname.slice(section.path.length + 1)) : null;

  return (
    <header className="glass sticky top-0 z-30 flex h-(--topbar-height) items-center gap-3 border-b border-border px-4 md:px-6">
      <IconButton label="Open navigation" className="md:hidden" onClick={onOpenMobileNav}>
        <Menu />
      </IconButton>
      <nav aria-label="Breadcrumb" className="min-w-0 flex-1">
        <ol className="flex items-center gap-1.5 text-callout">
          <li className="truncate text-primary">
            {section ? (sub ? <Link to={section.path} className="text-secondary hover:text-primary">{section.label}</Link> : section.label) : pathname === '/design-system' ? 'Design system' : ''}
          </li>
          {sub && (
            <>
              <ChevronRight aria-hidden className="size-3.5 text-tertiary" />
              <li aria-current="page" className="truncate font-mono text-caption text-primary">{sub}</li>
            </>
          )}
        </ol>
      </nav>

      <button
        type="button"
        onClick={onOpenPalette}
        className="hidden h-8 w-56 items-center gap-2 rounded-control border border-border bg-surface-subtle/60 px-2.5 text-callout text-tertiary transition-colors hover:text-secondary sm:flex"
      >
        <Search aria-hidden className="size-3.5" />
        <span className="flex-1 text-left">Search</span>
        <kbd className="rounded-[4px] border border-border px-1 font-sans text-caption">{isMac ? '⌘' : 'Ctrl'} K</kbd>
      </button>
      <IconButton label="Search" className="sm:hidden" onClick={onOpenPalette}>
        <Search />
      </IconButton>

      <Tooltip content="Customer, order, payment and inventory services are in-process simulations backed by PostgreSQL. Notifications are recorded, not sent. No external system is called.">
        <span tabIndex={0} className="hidden h-6 items-center gap-1.5 rounded-pill border border-warning/30 bg-warning/10 px-2.5 text-caption text-warning lg:inline-flex">
          <span aria-hidden className="size-1.5 rounded-full bg-warning" />
          Simulated services
        </span>
      </Tooltip>

      <IconButton label={theme === 'dark' ? 'Switch to light theme' : 'Switch to dark theme'} onClick={toggleTheme}>
        {theme === 'dark' ? <Sun /> : <Moon />}
      </IconButton>

      {user && (
        <DropdownMenu.Root>
          <DropdownMenu.Trigger
            aria-label={`Account menu for ${user.displayName}`}
            className="grid size-8 place-items-center rounded-full bg-accent/15 text-caption font-semibold text-accent hover:bg-accent/25"
          >
            {initials(user.displayName)}
          </DropdownMenu.Trigger>
          <DropdownMenu.Portal>
            <DropdownMenu.Content
              align="end"
              sideOffset={8}
              className="glass z-50 w-60 rounded-panel border border-border-strong p-1 shadow-raised"
            >
              <div className="px-2.5 py-2">
                <p className="truncate text-callout text-primary">{user.displayName}</p>
                <p className="truncate text-caption text-secondary">{user.email}</p>
                <p className="mt-1 text-caption text-tertiary">{user.roles.map((r) => roleLabels[r] ?? r).join(', ')}</p>
              </div>
              <DropdownMenu.Separator className="my-1 h-px bg-border" />
              <DropdownMenu.Item asChild>
                <Link to="/design-system" className="flex h-8 items-center gap-2 rounded-control px-2.5 text-callout text-primary outline-none data-highlighted:bg-accent/15">
                  <Palette aria-hidden className="size-4 text-secondary" strokeWidth={1.5} />
                  Design system
                </Link>
              </DropdownMenu.Item>
              <DropdownMenu.Item
                onSelect={() => void logout()}
                className="flex h-8 cursor-default items-center gap-2 rounded-control px-2.5 text-callout text-primary outline-none data-highlighted:bg-accent/15"
              >
                <LogOut aria-hidden className="size-4 text-secondary" strokeWidth={1.5} />
                Sign out
              </DropdownMenu.Item>
            </DropdownMenu.Content>
          </DropdownMenu.Portal>
        </DropdownMenu.Root>
      )}
    </header>
  );
}
