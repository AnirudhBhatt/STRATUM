import { useMemo, useState } from 'react';
import { useNavigate } from 'react-router';
import { Plus, Trash2 } from 'lucide-react';
import { Button, Dialog, ErrorPanel, IconButton, Input, Segmented, Select, Skeleton, useToast } from '@/components/ui';
import { useAuth } from '@/lib/auth';
import { ApiError } from '@/lib/api';
import { formatMoney } from '@/lib/format';
import { Permission } from '@/lib/permissions';
import { useCatalogue, useCreateTransaction } from '@/lib/queries';
import { scenarios } from '@/lib/types';

type Type = 'ORDER_FULFILLMENT' | 'DIGITAL_ORDER';
interface Line { sku: string; quantity: string }

const tokens = [
  { value: 'tok_sim_visa', label: 'Simulated card (tok_sim_visa)' },
  { value: 'tok_sim_mastercard', label: 'Simulated card (tok_sim_mastercard)' },
  { value: 'tok_sim_declined', label: 'Always declined (tok_sim_declined)' },
];

/**
 * Starts a transaction against the simulated services. Prices come from the catalogue on the server; the total shown
 * here is a preview from the same catalogue. The idempotency key is fixed per dialog, so a double submit is one order.
 */
export function NewTransactionDialog({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  return (
    <Dialog
      open={open}
      onOpenChange={onOpenChange}
      title="New transaction"
      description="Runs a Saga against the simulated customer, order, payment, inventory and notification services."
    >
      {open && <NewTransactionForm onDone={() => onOpenChange(false)} />}
    </Dialog>
  );
}

function NewTransactionForm({ onDone }: { onDone: () => void }) {
  const { can } = useAuth();
  const navigate = useNavigate();
  const toast = useToast();
  const catalogue = useCatalogue(true);
  const create = useCreateTransaction();
  const [key] = useState(() => crypto.randomUUID());
  const [type, setType] = useState<Type>('ORDER_FULFILLMENT');
  const [customerRef, setCustomerRef] = useState('CUS-10001');
  const [lines, setLines] = useState<Line[]>([{ sku: '', quantity: '1' }]);
  const [token, setToken] = useState('tok_sim_visa');
  const [scenario, setScenario] = useState('NONE');

  const products = useMemo(
    () => (catalogue.data?.products ?? []).filter((p) => (type === 'DIGITAL_ORDER' ? p.digital : true)),
    [catalogue.data, type],
  );
  const priced = lines.map((l) => ({ ...l, product: products.find((p) => p.sku === l.sku), qty: Number(l.quantity) }));
  const total = priced.reduce((sum, l) => sum + (l.product ? l.product.unitPrice * (Number.isFinite(l.qty) ? l.qty : 0) : 0), 0);
  const valid = priced.every((l) => l.product && Number.isInteger(l.qty) && l.qty >= 1 && l.qty <= 100);
  const fieldErrors = create.error instanceof ApiError ? create.error.fieldErrors : [];

  const submit = () => {
    create.mutate(
      {
        key,
        body: {
          type,
          customerRef,
          items: priced.map((l) => ({ sku: l.sku, quantity: l.qty })),
          payment: { tokenRef: token },
          scenario: scenario === 'NONE' ? undefined : scenario,
        },
      },
      {
        onSuccess: (tx) => {
          toast({ title: `Transaction ${tx.reference} accepted`, description: 'The Saga runs in the background.', tone: 'success' });
          onDone();
          void navigate(`/transactions/${tx.id}`);
        },
      },
    );
  };

  if (catalogue.error) return <ErrorPanel error={catalogue.error} onRetry={() => void catalogue.refetch()} />;
  if (catalogue.isPending) return <Skeleton className="h-64 w-full" />;

  const customer = catalogue.data.customers.find((c) => c.ref === customerRef);
  const setLine = (i: number, patch: Partial<Line>) => setLines((ls) => ls.map((l, j) => (j === i ? { ...l, ...patch } : l)));

  return (
    <form
      className="flex flex-col gap-5"
      onSubmit={(e) => {
        e.preventDefault();
        if (valid) submit();
      }}
    >
      <Segmented<Type>
        label="Transaction type"
        value={type}
        onValueChange={(t) => {
          setType(t);
          setLines([{ sku: '', quantity: '1' }]);
        }}
        options={[
          { value: 'ORDER_FULFILLMENT', label: 'Order fulfilment' },
          { value: 'DIGITAL_ORDER', label: 'Digital order' },
        ]}
      />

      <div className="flex flex-col gap-1.5">
        <span className="text-caption text-secondary">Customer</span>
        <Select
          label="Customer"
          value={customerRef}
          onValueChange={setCustomerRef}
          options={catalogue.data.customers.map((c) => ({
            value: c.ref,
            label: `${c.name} · ${c.ref}${c.status !== 'ACTIVE' ? ` (${c.status.toLowerCase()})` : ''}`,
          }))}
        />
        {customer && (
          <span className="text-caption text-tertiary">Credit limit {formatMoney(customer.creditLimit, 'USD')}</span>
        )}
      </div>

      <fieldset className="flex flex-col gap-2">
        <legend className="mb-1.5 text-caption text-secondary">Items</legend>
        {lines.map((line, i) => (
          <div key={i} className="flex items-end gap-2">
            <Select
              className="min-w-0 flex-1"
              label={`Item ${i + 1} product`}
              placeholder="Choose a product"
              value={line.sku}
              onValueChange={(sku) => setLine(i, { sku })}
              options={products.map((p) => ({
                value: p.sku,
                label: `${p.name} · ${formatMoney(p.unitPrice, 'USD')}${p.digital ? '' : ` · ${p.available ?? 0} in stock`}`,
              }))}
            />
            <Input
              aria-label={`Item ${i + 1} quantity`}
              type="number"
              min={1}
              max={100}
              className="w-20"
              value={line.quantity}
              onChange={(e) => setLine(i, { quantity: e.target.value })}
            />
            <IconButton label={`Remove item ${i + 1}`} disabled={lines.length === 1} onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))}>
              <Trash2 />
            </IconButton>
          </div>
        ))}
        {lines.length < 5 && (
          <Button size="sm" variant="ghost" icon={<Plus />} className="self-start" onClick={() => setLines((ls) => [...ls, { sku: '', quantity: '1' }])}>
            Add item
          </Button>
        )}
      </fieldset>

      <div className="flex flex-col gap-1.5">
        <span className="text-caption text-secondary">Payment token</span>
        <Select label="Payment token" value={token} onValueChange={setToken} options={tokens} />
      </div>

      {can(Permission.SimulationScenario) && (
        <div className="flex flex-col gap-1.5">
          <span className="text-caption text-secondary">Failure scenario</span>
          <Select
            label="Failure scenario"
            value={scenario}
            onValueChange={setScenario}
            options={[{ value: 'NONE', label: 'None: run normally' }, ...scenarios.map((s) => ({ value: s.value, label: s.label }))]}
          />
          <span className="text-caption text-tertiary">
            {scenarios.find((s) => s.value === scenario)?.detail ?? 'Services behave according to their current fault profiles.'}
          </span>
        </div>
      )}

      {create.error && (
        <ErrorPanel
          error={
            fieldErrors.length > 0
              ? new ApiError(400, 'VALIDATION', 'Check the order', fieldErrors.map((f) => `${f.field} ${f.message}`).join('; '))
              : create.error
          }
        />
      )}

      <div className="flex items-center justify-between gap-3 border-t border-border pt-4">
        <p className="text-callout text-secondary">
          Total <span className="tnum text-primary">{formatMoney(total, 'USD')}</span>
          <span className="block text-caption text-tertiary">Priced by the server from the catalogue.</span>
        </p>
        <div className="flex gap-2">
          <Button variant="ghost" onClick={onDone}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" disabled={!valid} loading={create.isPending}>
            Start transaction
          </Button>
        </div>
      </div>
    </form>
  );
}
