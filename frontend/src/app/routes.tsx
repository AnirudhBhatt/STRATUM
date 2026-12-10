import type { ComponentType, ReactNode } from 'react';
import { createBrowserRouter, type RouteObject } from 'react-router';
import { AppShell } from '@/components/shell/AppShell';
import { navigation, type NavItem } from '@/components/shell/navigation';
import { useAuth } from '@/lib/auth';
import { Permission } from '@/lib/permissions';
import { LoginPage } from '@/pages/LoginPage';
import { ForbiddenPage, NotFoundPage } from '@/pages/StatusPages';

function RequirePermission({ permission, children }: { permission: Permission; children: ReactNode }) {
  const { can } = useAuth();
  return can(permission) ? children : <ForbiddenPage />;
}

/** Every section loads on demand, so signing in downloads only the shell and the first page. */
const lazyPages: Record<string, () => Promise<ComponentType>> = {
  '/overview': async () => (await import('@/pages/OverviewPage')).OverviewPage,
  '/transactions': async () => (await import('@/pages/transactions/TransactionsPage')).TransactionsPage,
  '/events': async () => (await import('@/pages/EventsPage')).EventsPage,
  '/services': async () => (await import('@/pages/ServicesPage')).ServicesPage,
  '/alerts': async () => (await import('@/pages/alerts/AlertsPage')).AlertsPage,
  '/analytics': async () => (await import('@/pages/analytics/AnalyticsPage')).AnalyticsPage,
  '/audit': async () => (await import('@/pages/AuditPage')).AuditPage,
  '/admin': async () => (await import('@/pages/AdminPage')).AdminPage,
  '/topology': async () => (await import('@/pages/topology/TopologyPage')).TopologyPage,
};

function sectionRoute(item: NavItem): RouteObject {
  const load = lazyPages[item.path]!;
  return {
    path: item.path.slice(1),
    lazy: async () => {
      const Component = await load();
      return { element: <RequirePermission permission={item.permission}><Component /></RequirePermission> };
    },
  };
}

export const router = createBrowserRouter([
  // The public front page. Loaded on demand: it carries its own 3D scene, which the console does not need.
  {
    index: true,
    lazy: async () => ({ Component: (await import('@/pages/landing/LandingPage')).LandingPage }),
    HydrateFallback: () => <div className="min-h-full bg-black" />,
  },
  { path: '/login', element: <LoginPage /> },
  {
    element: <AppShell />,
    children: [
      ...navigation.map(sectionRoute),
      {
        path: 'transactions/:id',
        lazy: async () => {
          const { TransactionDetailPage } = await import('@/pages/transactions/TransactionDetailPage');
          return {
            element: (
              <RequirePermission permission={Permission.TransactionRead}>
                <TransactionDetailPage />
              </RequirePermission>
            ),
          };
        },
      },
      // Loaded on demand: it pulls in the chart library, which the shell does not need.
      { path: 'design-system', lazy: async () => ({ Component: (await import('@/pages/DesignSystemPage')).DesignSystemPage }) },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]);
