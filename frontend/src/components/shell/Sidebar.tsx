import { NavLink } from 'react-router';
import { PanelLeftClose, PanelLeftOpen } from 'lucide-react';
import { cn } from '@/lib/cn';
import { useAuth } from '@/lib/auth';
import { navigation, type NavItem } from './navigation';

function Mark() {
  return (
    <svg aria-hidden viewBox="0 0 32 32" className="size-6 shrink-0">
      <rect width="32" height="32" rx="8" fill="var(--canvas-raised)" />
      <g fill="none" stroke="var(--accent)" strokeWidth="2" strokeLinecap="round">
        <path d="M8 11h16" />
        <path d="M10 16h12" opacity=".75" />
        <path d="M12 21h8" opacity=".5" />
      </g>
    </svg>
  );
}

function Item({ item, collapsed }: { item: NavItem; collapsed: boolean }) {
  const Icon = item.icon;
  return (
    <li>
      <NavLink
        to={item.path}
        title={collapsed ? item.label : undefined}
        className={({ isActive }) =>
          cn(
            'flex h-8 items-center gap-2.5 rounded-control px-2.5 text-callout transition-colors duration-(--dur-fast)',
            isActive ? 'bg-surface-subtle text-primary' : 'text-secondary hover:bg-surface-subtle/60 hover:text-primary',
            collapsed && 'justify-center px-0',
          )
        }
      >
        <Icon aria-hidden className="size-4 shrink-0" strokeWidth={1.5} />
        <span className={cn(collapsed && 'sr-only')}>{item.label}</span>
      </NavLink>
    </li>
  );
}

export function Sidebar({ collapsed, onToggle }: { collapsed: boolean; onToggle: () => void }) {
  const { can } = useAuth();
  const visible = navigation.filter((item) => can(item.permission));
  const primary = visible.filter((item) => !item.secondary);
  const secondary = visible.filter((item) => item.secondary);

  return (
    <aside
      className={cn(
        'sticky top-0 hidden h-screen shrink-0 flex-col bg-canvas px-3 pt-3 pb-3 md:flex',
        'transition-[width] duration-(--dur-base) ease-standard',
        collapsed ? 'w-(--sidebar-width-collapsed)' : 'w-(--sidebar-width)',
      )}
    >
      <div className={cn('flex h-[calc(var(--topbar-height)-12px)] items-center gap-2.5 px-1.5', collapsed && 'justify-center px-0')}>
        <Mark />
        {!collapsed && <span className="text-callout font-semibold tracking-[0.12em] text-primary">STRATUM</span>}
      </div>
      <nav aria-label="Primary" className="mt-4 flex flex-1 flex-col">
        <ul className="flex flex-col gap-0.5">
          {primary.map((item) => (
            <Item key={item.path} item={item} collapsed={collapsed} />
          ))}
        </ul>
        {secondary.length > 0 && (
          <ul className="mt-8 flex flex-col gap-0.5">
            {secondary.map((item) => (
              <Item key={item.path} item={item} collapsed={collapsed} />
            ))}
          </ul>
        )}
      </nav>
      <button
        type="button"
        onClick={onToggle}
        aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
        aria-expanded={!collapsed}
        className={cn(
          'flex h-8 items-center gap-2.5 rounded-control px-2.5 text-caption text-tertiary hover:bg-surface-subtle hover:text-primary',
          collapsed && 'justify-center px-0',
        )}
      >
        {collapsed ? <PanelLeftOpen aria-hidden className="size-4" strokeWidth={1.5} /> : <PanelLeftClose aria-hidden className="size-4" strokeWidth={1.5} />}
        {!collapsed && 'Collapse'}
      </button>
    </aside>
  );
}
