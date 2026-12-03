import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { tokenStore, UNAUTHORIZED_EVENT } from '../api/client';
import { publicApi } from '../api/public';
import type { AuthResponse, MeResponse, RegisterRequest } from '../api/types';
import { clearOfflineData } from '../offline/runtime';

interface AuthValue {
  token: string | null;
  me: MeResponse | null;
  loading: boolean;
  sessionExpired: boolean;
  login: (email: string, password: string) => Promise<AuthResponse>;
  register: (request: RegisterRequest) => Promise<AuthResponse>;
  logout: () => void;
  refreshMe: () => Promise<void>;
}

const AuthContext = createContext<AuthValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [token, setToken] = useState<string | null>(() => tokenStore.get());
  const [me, setMe] = useState<MeResponse | null>(null);
  const [loading, setLoading] = useState<boolean>(() => !!tokenStore.get());
  const [sessionExpired, setSessionExpired] = useState(false);

  const refreshMe = useCallback(async () => {
    const requestToken = tokenStore.get();
    if (!requestToken) {
      setMe(null);
      setLoading(false);
      return;
    }
    setLoading(true);
    try {
      const profile = await publicApi.me();
      if (tokenStore.get() === requestToken) setMe(profile);
    } catch {
      if (tokenStore.get() === requestToken) setMe(null);
    } finally {
      if (tokenStore.get() === requestToken) setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refreshMe();
  }, [token, refreshMe]);

  useEffect(() => {
    const onUnauthorized = () => {
      setToken(null);
      setMe(null);
      setSessionExpired(true);
    };
    window.addEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, onUnauthorized);
  }, []);

  const accept = useCallback((res: AuthResponse) => {
    tokenStore.set(res.token);
    setSessionExpired(false);
    setToken(res.token);
    return res;
  }, []);

  const value = useMemo<AuthValue>(
    () => ({
      token,
      me,
      loading,
      sessionExpired,
      login: async (email, password) => accept(await publicApi.login(email, password)),
      register: async (request) => accept(await publicApi.register(request)),
      logout: () => {
        tokenStore.clear();
        void clearOfflineData();
        setToken(null);
        setMe(null);
      },
      refreshMe,
    }),
    [token, me, loading, sessionExpired, accept, refreshMe],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthValue {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used inside AuthProvider');
  return ctx;
}
