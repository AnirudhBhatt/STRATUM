import { useState } from 'react';
import { Check, Plus } from 'lucide-react';
import {
  Button, Dialog, Drawer, ErrorPanel, Input, KeyValueList, Skeleton, StatusBadge, Table, Tabs, useToast, type Column,
} from '@/components/ui';
import { PageHeader } from '@/components/shell/PageHeader';
import { useAuth } from '@/lib/auth';
import { ApiError } from '@/lib/api';
import { formatDuration, formatRelative, formatTimestamp, humanize } from '@/lib/format';
import { Permission, roleLabels } from '@/lib/permissions';
import { useCreateUser, useRetryPolicies, useRoles, useUpdateRetryPolicy, useUpdateUser, useUsers } from '@/lib/queries';
import type { AdminUser, RetryPolicy, Role } from '@/lib/types';

export function AdminPage() {
  const { can } = useAuth();
  const users = can(Permission.UserManage);
  return (
    <>
      <PageHeader title="Administration" description="Retry policies for the simulated services, and who can use the console." />
      <Tabs
        label="Administration sections"
        items={[
          { value: 'policies', label: 'Retry policies', content: <RetryPolicies /> },
          ...(users
            ? [
                { value: 'users', label: 'Users', content: <Users /> },
                { value: 'roles', label: 'Roles', content: <RolesMatrix /> },
              ]
            : []),
        ]}
      />
    </>
  );
}

const policyColumns: Column<RetryPolicy>[] = [
  { key: 'service', header: 'Service', cell: (p) => p.serviceCode },
  { key: 'attempts', header: 'Max attempts', align: 'right', cell: (p) => p.maxAttempts },
  { key: 'initial', header: 'First backoff', align: 'right', cell: (p) => formatDuration(p.initialBackoffMs) },
  { key: 'mult', header: 'Multiplier', align: 'right', cell: (p) => `×${p.backoffMultiplier}` },
  { key: 'max', header: 'Max backoff', align: 'right', cell: (p) => formatDuration(p.maxBackoffMs) },
  { key: 'timeout', header: 'Call timeout', align: 'right', cell: (p) => formatDuration(p.timeoutMs) },
];

function RetryPolicies() {
  const policies = useRetryPolicies();
  const [editing, setEditing] = useState<RetryPolicy | null>(null);
  if (policies.error) return <ErrorPanel error={policies.error} onRetry={() => void policies.refetch()} />;
  return (
    <>
      <p className="mb-4 max-w-2xl text-callout text-secondary">
        Applied by the service gateway to every call of a step. A change takes effect on the next call and is audited.
      </p>
      <Table caption="Retry policies" columns={policyColumns} rows={policies.data ?? []} loading={policies.isPending} rowKey={(p) => p.serviceCode} onRowClick={setEditing} />
      <Dialog open={editing !== null} onOpenChange={(o) => !o && setEditing(null)} title={`Retry policy · ${editing?.serviceCode ?? ''}`}>
        {editing && <PolicyForm key={editing.serviceCode} policy={editing} onDone={() => setEditing(null)} />}
      </Dialog>
    </>
  );
}

function PolicyForm({ policy, onDone }: { policy: RetryPolicy; onDone: () => void }) {
  const toast = useToast();
  const save = useUpdateRetryPolicy();
  const [v, setV] = useState({
    maxAttempts: String(policy.maxAttempts), initialBackoffMs: String(policy.initialBackoffMs),
    backoffMultiplier: String(policy.backoffMultiplier), maxBackoffMs: String(policy.maxBackoffMs), timeoutMs: String(policy.timeoutMs),
  });
  const n = Object.fromEntries(Object.entries(v).map(([k, x]) => [k, Number(x)])) as Record<keyof typeof v, number>;
  const errors: Partial<Record<keyof typeof v, string>> = {
    maxAttempts: Number.isInteger(n.maxAttempts) && n.maxAttempts >= 1 && n.maxAttempts <= 10 ? undefined : '1 to 10',
    initialBackoffMs: n.initialBackoffMs >= 0 ? undefined : 'Zero or more',
    backoffMultiplier: n.backoffMultiplier >= 1 && n.backoffMultiplier <= 10 ? undefined : '1 to 10',
    maxBackoffMs: n.maxBackoffMs >= n.initialBackoffMs ? undefined : 'At least the first backoff',
    timeoutMs: n.timeoutMs >= 50 && n.timeoutMs <= 60000 ? undefined : '50 to 60000',
  };
  const valid = Object.values(errors).every((e) => !e);
  const field = (key: keyof typeof v, label: string) => (
    <Input label={label} type="number" value={v[key]} error={errors[key]} onChange={(e) => setV({ ...v, [key]: e.target.value })} />
  );
  return (
    <form
      className="flex flex-col gap-4"
      onSubmit={(e) => {
        e.preventDefault();
        if (!valid) return;
        save.mutate(
          { serviceCode: policy.serviceCode, ...n },
          {
            onSuccess: () => {
              toast({ title: `Retry policy for ${policy.serviceCode} saved`, tone: 'success' });
              onDone();
            },
          },
        );
      }}
    >
      <div className="grid grid-cols-2 gap-3">
        {field('maxAttempts', 'Max attempts')}
        {field('timeoutMs', 'Call timeout (ms)')}
        {field('initialBackoffMs', 'First backoff (ms)')}
        {field('backoffMultiplier', 'Backoff multiplier')}
        {field('maxBackoffMs', 'Max backoff (ms)')}
      </div>
      {save.error && <ErrorPanel error={save.error} />}
      <div className="flex justify-end gap-2">
        <Button variant="ghost" onClick={onDone}>Cancel</Button>
        <Button type="submit" variant="primary" disabled={!valid} loading={save.isPending}>Save policy</Button>
      </div>
    </form>
  );
}

const userColumns: Column<AdminUser>[] = [
  {
    key: 'name', header: 'User',
    cell: (u) => (
      <span className="flex flex-col">
        <span className="text-primary">{u.displayName}</span>
        <span className="text-caption text-tertiary">{u.email}</span>
      </span>
    ),
  },
  { key: 'roles', header: 'Roles', cell: (u) => <span className="text-secondary">{u.roles.map((r) => roleLabels[r] ?? humanize(r)).join(', ')}</span> },
  {
    key: 'state', header: 'State',
    cell: (u) => (!u.enabled ? <StatusBadge status="DISABLED" tone="neutral" /> : u.locked ? <StatusBadge status="LOCKED" tone="warning" /> : <StatusBadge status="ACTIVE" tone="success" />),
  },
  { key: 'login', header: 'Last sign-in', align: 'right', cell: (u) => (u.lastLoginAt ? formatRelative(u.lastLoginAt) : 'Never') },
];

function Users() {
  const users = useUsers();
  const roles = useRoles();
  const [selected, setSelected] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const user = users.data?.find((u) => u.id === selected) ?? null;
  if (users.error) return <ErrorPanel error={users.error} onRetry={() => void users.refetch()} />;
  return (
    <>
      <div className="mb-4 flex justify-end">
        <Button variant="primary" icon={<Plus />} onClick={() => setCreating(true)}>New user</Button>
      </div>
      <Table caption="Users" columns={userColumns} rows={users.data ?? []} loading={users.isPending} rowKey={(u) => u.id} selectedKey={selected ?? undefined} onRowClick={(u) => setSelected(u.id)} />
      <Drawer open={user !== null} onOpenChange={(o) => !o && setSelected(null)} title={user?.displayName ?? ''} description={user?.email}>
        {user && roles.data && <UserEditor key={user.id + user.roles.join() + user.enabled + user.locked} user={user} roles={roles.data} />}
      </Drawer>
      <Dialog open={creating} onOpenChange={setCreating} title="New user" description="The user signs in with this email and password.">
        {creating && roles.data && <CreateUserForm roles={roles.data} onDone={() => setCreating(false)} />}
      </Dialog>
    </>
  );
}

function RoleChecklist({ roles, value, onChange }: { roles: Role[]; value: string[]; onChange: (v: string[]) => void }) {
  return (
    <fieldset className="flex flex-col gap-2">
      <legend className="mb-1.5 text-caption text-secondary">Roles</legend>
      {roles.map((r) => (
        <label key={r.code} className="flex items-start gap-2.5 text-callout text-primary">
          <input
            type="checkbox"
            className="mt-0.5 size-4 accent-(--accent)"
            checked={value.includes(r.code)}
            onChange={(e) => onChange(e.target.checked ? [...value, r.code] : value.filter((c) => c !== r.code))}
          />
          <span>
            {r.name}
            <span className="block text-caption text-tertiary">{r.description}</span>
          </span>
        </label>
      ))}
    </fieldset>
  );
}

function UserEditor({ user, roles }: { user: AdminUser; roles: Role[] }) {
  const { user: me } = useAuth();
  const toast = useToast();
  const update = useUpdateUser();
  const [name, setName] = useState(user.displayName);
  const [selectedRoles, setSelectedRoles] = useState(user.roles);
  const self = me?.id === user.id;
  const send = (body: Parameters<typeof update.mutate>[0], title: string) =>
    update.mutate(body, {
      onSuccess: () => toast({ title, tone: 'success' }),
      onError: (e) => toast({ title: 'Not saved', description: e.message, tone: 'danger' }),
    });
  const changed = name.trim() !== user.displayName || selectedRoles.slice().sort().join() !== user.roles.slice().sort().join();

  return (
    <div className="flex flex-col gap-6">
      <KeyValueList
        items={[
          { label: 'State', value: !user.enabled ? 'Disabled' : user.locked ? 'Locked after failed sign-ins' : 'Active' },
          { label: 'Last sign-in', value: user.lastLoginAt ? formatTimestamp(user.lastLoginAt) : 'Never' },
          { label: 'Created', value: formatTimestamp(user.createdAt) },
        ]}
      />
      <Input label="Display name" maxLength={120} value={name} onChange={(e) => setName(e.target.value)} />
      <RoleChecklist roles={roles} value={selectedRoles} onChange={setSelectedRoles} />
      {self && <p className="text-caption text-tertiary">You cannot disable yourself or remove your own administrator role.</p>}
      <div className="flex flex-wrap justify-end gap-2">
        {user.locked && <Button onClick={() => send({ id: user.id, unlock: true }, 'Account unlocked')}>Unlock</Button>}
        <Button
          variant={user.enabled ? 'danger' : 'secondary'}
          disabled={self}
          onClick={() => send({ id: user.id, enabled: !user.enabled }, user.enabled ? 'User disabled and signed out' : 'User enabled')}
        >
          {user.enabled ? 'Disable' : 'Enable'}
        </Button>
        <Button
          variant="primary"
          disabled={!changed || selectedRoles.length === 0 || name.trim().length === 0}
          loading={update.isPending}
          onClick={() => send({ id: user.id, displayName: name.trim(), roles: selectedRoles }, 'User saved')}
        >
          Save changes
        </Button>
      </div>
    </div>
  );
}

function CreateUserForm({ roles, onDone }: { roles: Role[]; onDone: () => void }) {
  const toast = useToast();
  const create = useCreateUser();
  const [email, setEmail] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [password, setPassword] = useState('');
  const [selectedRoles, setSelectedRoles] = useState<string[]>(['VIEWER']);
  const fieldError = (f: string) => (create.error instanceof ApiError ? create.error.fieldErrors.find((e) => e.field === f)?.message : undefined);
  const valid = /.+@.+\..+/.test(email) && displayName.trim() && password.length >= 12 && selectedRoles.length > 0;
  return (
    <form
      className="flex flex-col gap-4"
      onSubmit={(e) => {
        e.preventDefault();
        if (!valid) return;
        create.mutate(
          { email: email.trim(), displayName: displayName.trim(), password, roles: selectedRoles },
          {
            onSuccess: (u) => {
              toast({ title: `${u.displayName} can now sign in`, tone: 'success' });
              onDone();
            },
          },
        );
      }}
    >
      <Input label="Email" type="email" autoComplete="off" value={email} error={fieldError('email')} onChange={(e) => setEmail(e.target.value)} />
      <Input label="Display name" maxLength={120} value={displayName} error={fieldError('displayName')} onChange={(e) => setDisplayName(e.target.value)} />
      <Input
        label="Initial password"
        type="password"
        autoComplete="new-password"
        hint="At least 12 characters. Share it with the user over a secure channel."
        value={password}
        error={fieldError('password')}
        onChange={(e) => setPassword(e.target.value)}
      />
      <RoleChecklist roles={roles} value={selectedRoles} onChange={setSelectedRoles} />
      {create.error && !(create.error instanceof ApiError && create.error.fieldErrors.length > 0) && <ErrorPanel error={create.error} />}
      <div className="flex justify-end gap-2">
        <Button variant="ghost" onClick={onDone}>Cancel</Button>
        <Button type="submit" variant="primary" disabled={!valid} loading={create.isPending}>Create user</Button>
      </div>
    </form>
  );
}

function RolesMatrix() {
  const roles = useRoles();
  if (roles.error) return <ErrorPanel error={roles.error} onRetry={() => void roles.refetch()} />;
  if (roles.isPending) return <Skeleton className="h-64 w-full" />;
  const permissions = Object.values(Permission);
  return (
    <>
      <p className="mb-4 max-w-2xl text-callout text-secondary">Roles and their permissions are fixed in the database seed. The API enforces them on every request.</p>
      <div className="overflow-auto rounded-panel border border-border bg-surface">
        <table className="w-full text-left">
          <caption className="sr-only">Permissions by role</caption>
          <thead>
            <tr className="border-b border-border">
              <th scope="col" className="h-9 px-4 text-micro text-tertiary">Permission</th>
              {roles.data.map((r) => (
                <th key={r.code} scope="col" className="h-9 px-4 text-center text-micro text-tertiary">{r.name}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {permissions.map((p) => (
              <tr key={p} className="border-b border-border last:border-0">
                <th scope="row" className="h-10 px-4 font-mono text-caption font-normal text-secondary">{p}</th>
                {roles.data.map((r) => (
                  <td key={r.code} className="px-4 text-center">
                    {r.permissions.includes(p) ? (
                      <Check aria-label="Granted" className="mx-auto size-4 text-success" />
                    ) : (
                      <span aria-label="Not granted" className="text-tertiary">·</span>
                    )}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}
