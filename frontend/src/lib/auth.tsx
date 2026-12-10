import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { authApi, onSessionChange, refreshSession, type AuthenticatedUser } from './api';
import type { Permission } from './permissions';

type Status = 'restoring' | 'authenticated' | 'anonymous';

interface AuthContextValue {
  status: Status;
  user: AuthenticatedUser | null;
  login: (email: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
  can: (permission: Permission) => boolean;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<AuthenticatedUser | null>(null);
  const [status, setStatus] = useState<Status>('restoring');

  useEffect(() => {
    const unsubscribe = onSessionChange((session) => {
      setUser(session?.user ?? null);
      setStatus(session ? 'authenticated' : 'anonymous');
    });
    // A page load has no access token in memory; the refresh cookie restores the session if one exists.
    refreshSession().catch(() => setStatus('anonymous'));
    return unsubscribe;
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    await authApi.login(email, password);
  }, []);

  const logout = useCallback(async () => {
    await authApi.logout();
  }, []);

  const value = useMemo<AuthContextValue>(
    () => ({ status, user, login, logout, can: (p) => user?.permissions.includes(p) ?? false }),
    [status, user, login, logout],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const context = useContext(AuthContext);
  if (!context) throw new Error('useAuth must be used inside <AuthProvider>');
  return context;
}
