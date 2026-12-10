import {
  Activity, BarChart3, Bell, Boxes, LayoutGrid, Network, ScrollText, Settings2, ArrowLeftRight, type LucideIcon,
} from 'lucide-react';
import { Permission } from '@/lib/permissions';

export interface NavItem {
  path: string;
  label: string;
  icon: LucideIcon;
  /** The permission the page's API calls need. Items the user cannot use are not shown. */
  permission: Permission;
  description: string;
  /** Second group (Audit, Administration) sits apart from the operational pages. */
  secondary?: boolean;
}

export const navigation: NavItem[] = [
  { path: '/overview', label: 'Overview', icon: LayoutGrid, permission: Permission.TransactionRead, description: 'Throughput, outcomes and service health at a glance.' },
  { path: '/transactions', label: 'Transactions', icon: ArrowLeftRight, permission: Permission.TransactionRead, description: 'Every saga, its steps, compensations and recovery history.' },
  { path: '/topology', label: 'Topology', icon: Network, permission: Permission.ServiceRead, description: 'The orchestration engine and its simulated services, with live traffic.' },
  { path: '/events', label: 'Events', icon: Activity, permission: Permission.EventRead, description: 'Outbox, consumed events and dead letters with replay.' },
  { path: '/services', label: 'Services', icon: Boxes, permission: Permission.ServiceRead, description: 'Health, circuit breakers and fault profiles of simulated services.' },
  { path: '/alerts', label: 'Alerts', icon: Bell, permission: Permission.AlertRead, description: 'Rules and the alerts they raised.' },
  { path: '/analytics', label: 'Analytics', icon: BarChart3, permission: Permission.AnalyticsRead, description: 'Outcome, latency and failure trends over time.' },
  { path: '/audit', label: 'Audit', icon: ScrollText, permission: Permission.AuditRead, description: 'Who changed what, with trace ids.', secondary: true },
  { path: '/admin', label: 'Administration', icon: Settings2, permission: Permission.ServiceConfigure, description: 'Retry policies and operational settings.', secondary: true },
];

export function navItemFor(pathname: string): NavItem | undefined {
  return navigation.find((item) => pathname === item.path || pathname.startsWith(item.path + '/'));
}
