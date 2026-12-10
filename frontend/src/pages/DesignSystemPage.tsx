import { useMemo, useState, type ReactNode } from 'react';
import { Inbox, Plus, RotateCcw, Trash2 } from 'lucide-react';
import { PageHeader } from '@/components/shell/PageHeader';
import {
  Button, Dialog, Drawer, EmptyState, ErrorPanel, FilterBar, IconButton, Input, MetricStrip, Pagination,
  SearchField, Segmented, Select, Skeleton, Sparkline, StatusBadge, Table, Tabs, Timeline, Tooltip,
  useToast, type Column, type SortState,
} from '@/components/ui';
import { ChartFrame, seriesColors, TimeSeriesChart } from '@/components/ui/ChartFrame';
import { ApiError } from '@/lib/api';

/*
 * Component reference. Every value on this page is illustrative sample content for showing the components,
 * declared here in code and labelled as such on screen. Nothing here is read from, or claims to be, system data.
 */

function Section({ title, description, children }: { title: string; description?: string; children: ReactNode }) {
  return (
    <section className="border-t border-border py-10 first:border-0 first:pt-0">
      <h2 className="text-title text-primary">{title}</h2>
      {description && <p className="mt-1 max-w-2xl text-body text-secondary">{description}</p>}
      <div className="mt-6">{children}</div>
    </section>
  );
}

const typeScale = [
  ['display', 'text-display', '40 / 44 · 600'],
  ['title', 'text-title', '24 / 30 · 600'],
  ['headline', 'text-headline', '17 / 24 · 600'],
  ['body', 'text-body', '14 / 21 · 400'],
  ['callout', 'text-callout', '13 / 18 · 500'],
  ['caption', 'text-caption', '12 / 16 · 500'],
  ['micro', 'text-micro', '11 / 14 · 600 caps'],
  ['metric-xl', 'text-metric-xl', '44 / 48 · 500'],
  ['metric', 'text-metric', '22 / 26 · 500'],
] as const;

const colours = [
  ['canvas', 'var(--canvas)'], ['canvas-raised', 'var(--canvas-raised)'], ['surface', 'var(--surface)'],
  ['surface-subtle', 'var(--surface-subtle)'], ['text-primary', 'var(--text-primary)'], ['text-secondary', 'var(--text-secondary)'],
  ['text-tertiary', 'var(--text-tertiary)'], ['accent', 'var(--accent)'], ['accent-violet', 'var(--accent-violet)'],
  ['success', 'var(--success)'], ['warning', 'var(--warning)'], ['danger', 'var(--danger)'],
] as const;

interface SampleRow {
  id: string;
  type: string;
  status: string;
  amount: number;
  steps: number;
}

const sampleRows: SampleRow[] = [
  { id: 'TXN-SAMPLE-0001', type: 'Order fulfilment', status: 'COMPLETED', amount: 129.0, steps: 6 },
  { id: 'TXN-SAMPLE-0002', type: 'Order fulfilment', status: 'COMPENSATED', amount: 54.5, steps: 4 },
  { id: 'TXN-SAMPLE-0003', type: 'Digital order', status: 'PROCESSING', amount: 19.99, steps: 3 },
  { id: 'TXN-SAMPLE-0004', type: 'Order fulfilment', status: 'PENDING_RECOVERY', amount: 310.0, steps: 2 },
  { id: 'TXN-SAMPLE-0005', type: 'Digital order', status: 'FAILED', amount: 8.0, steps: 1 },
];

// A deterministic illustrative curve (not a measurement) so the chart can be shown without a backend.
const base = Date.UTC(2026, 0, 1, 9, 0);
const sampleSeries = Array.from({ length: 24 }, (_, i) => ({
  t: base + i * 5 * 60_000,
  p50: Math.round(80 + 20 * Math.sin(i / 3)),
  p95: Math.round(180 + 50 * Math.sin(i / 3 + 0.6)),
  p99: Math.round(260 + 80 * Math.sin(i / 3 + 1.1)),
}));

const SampleNote = () => <span className="text-caption text-warning">Sample content for this reference page</span>;

export function DesignSystemPage() {
  const toast = useToast();
  const [range, setRange] = useState<'1h' | '24h' | '7d'>('1h');
  const [service, setService] = useState('all');
  const [query, setQuery] = useState('');
  const [sort, setSort] = useState<SortState>({ key: 'amount', direction: 'desc' });
  const [selected, setSelected] = useState<string | undefined>();
  const [page, setPage] = useState(0);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [loading, setLoading] = useState(false);

  const rows = useMemo(() => {
    const filtered = sampleRows.filter((r) => r.id.toLowerCase().includes(query.toLowerCase()));
    const dir = sort.direction === 'asc' ? 1 : -1;
    return [...filtered].sort((a, b) => {
      const av = a[sort.key as keyof SampleRow];
      const bv = b[sort.key as keyof SampleRow];
      return (av < bv ? -1 : av > bv ? 1 : 0) * dir;
    });
  }, [query, sort]);

  const columns: Column<SampleRow>[] = [
    { key: 'id', header: 'Transaction', cell: (r) => <span className="font-mono text-caption">{r.id}</span>, sortable: true },
    { key: 'type', header: 'Type', cell: (r) => r.type },
    { key: 'status', header: 'Status', cell: (r) => <StatusBadge status={r.status} /> },
    { key: 'steps', header: 'Steps', cell: (r) => r.steps, align: 'right', sortable: true },
    { key: 'amount', header: 'Amount', cell: (r) => `$${r.amount.toFixed(2)}`, align: 'right', sortable: true },
  ];

  const chips = [
    ...(service !== 'all' ? [{ key: 'service', label: 'Service', value: service }] : []),
    ...(query ? [{ key: 'query', label: 'Search', value: query }] : []),
  ];

  return (
    <>
      <PageHeader
        title="Design system"
        description="The STRATUM components and tokens in one place. Values shown here are sample content for the reference, not system data."
      />

      <Section title="Typography" description="SF Pro on Apple devices, Inter elsewhere. Numbers use tabular figures.">
        <dl className="divide-y divide-border">
          {typeScale.map(([name, cls, spec]) => (
            <div key={name} className="flex items-baseline gap-6 py-3">
              <dt className="w-28 shrink-0 text-caption text-tertiary">
                {name}
                <span className="block text-tertiary/80">{spec}</span>
              </dt>
              <dd className={`${cls} min-w-0 truncate text-primary`}>{name.startsWith('metric') ? '1,284.07' : 'Orchestrate with confidence'}</dd>
            </div>
          ))}
        </dl>
      </Section>

      <Section title="Colour" description="Colour carries state, never decoration. Switch the theme to see the light palette.">
        <ul className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
          {colours.map(([name, value]) => (
            <li key={name} className="overflow-hidden rounded-panel border border-border">
              <div className="h-14" style={{ background: value }} />
              <p className="bg-surface px-3 py-2 text-caption text-secondary">{name}</p>
            </li>
          ))}
        </ul>
        <div className="mt-6 flex flex-wrap items-center gap-5">
          {['COMPLETED', 'PROCESSING', 'PENDING_RECOVERY', 'COMPENSATED', 'FAILED', 'CREATED'].map((s) => (
            <StatusBadge key={s} status={s} />
          ))}
        </div>
        <div className="mt-4 flex flex-wrap items-center gap-2">
          {['HEALTHY', 'DEGRADED', 'DOWN', 'UNKNOWN', 'DEAD_LETTERED', 'REPLAYED'].map((s) => (
            <StatusBadge key={s} status={s} appearance="tint" />
          ))}
        </div>
      </Section>

      <Section title="Buttons and inputs">
        <div className="flex flex-wrap items-center gap-3">
          <Button variant="primary" icon={<Plus className="size-4" />}>New transaction</Button>
          <Button variant="secondary">Secondary</Button>
          <Button variant="ghost">Ghost</Button>
          <Button variant="danger" icon={<Trash2 className="size-4" />}>Discard</Button>
          <Button variant="secondary" size="sm" loading>Saving</Button>
          <Tooltip content="Retry from the failed step">
            <IconButton label="Retry">
              <RotateCcw />
            </IconButton>
          </Tooltip>
        </div>
        <div className="mt-6 grid max-w-3xl gap-4 sm:grid-cols-2">
          <Input label="Idempotency key" placeholder="order-2026-0001" hint="Repeating a key returns the original transaction." />
          <Input label="Amount" defaultValue="-5" error="Amount must be greater than zero." />
        </div>
        <div className="mt-6 flex flex-wrap items-center gap-3">
          <Segmented label="Time range" value={range} onValueChange={setRange} options={[{ value: '1h', label: '1h' }, { value: '24h', label: '24h' }, { value: '7d', label: '7d' }]} />
          <Select
            label="Service"
            value={service}
            onValueChange={setService}
            options={[{ value: 'all', label: 'All services' }, { value: 'PAYMENT', label: 'Payment' }, { value: 'INVENTORY', label: 'Inventory' }]}
          />
        </div>
      </Section>

      <Section title="Metrics and charts" description="One typographic strip instead of a row of cards. Charts allow at most four series, each with a fixed colour.">
        <div className="mb-2"><SampleNote /></div>
        <MetricStrip
          loading={loading}
          metrics={[
            { label: 'Accepted', value: '1,284', detail: 'last hour' },
            { label: 'Completed', value: '96.4%', tone: 'success' },
            { label: 'Compensated', value: '41', tone: 'warning' },
            { label: 'Awaiting recovery', value: null, detail: 'no data yet' },
            { label: 'p95 latency', value: <span className="flex items-center gap-3 whitespace-nowrap">212 ms <Sparkline label="p95 trend" values={sampleSeries.map((p) => p.p95)} /></span> },
          ]}
        />
        <Button className="mt-4" size="sm" variant="ghost" onClick={() => setLoading((v) => !v)}>
          {loading ? 'Show values' : 'Show loading state'}
        </Button>
        <ChartFrame
          className="mt-6"
          title="Step latency percentiles"
          description="Milliseconds, 5-minute buckets"
          legend={[{ label: 'p50', color: seriesColors[0] }, { label: 'p95', color: seriesColors[1] }, { label: 'p99', color: seriesColors[2] }]}
          caveat="Illustrative curve for the reference page, not a measurement."
          table={
            <Table
              caption="Step latency percentiles"
              rowKey={(r) => String(r.t)}
              rows={sampleSeries.slice(0, 6)}
              columns={[
                { key: 't', header: 'Time', cell: (r) => new Date(r.t).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' }) },
                { key: 'p50', header: 'p50', cell: (r) => `${r.p50} ms`, align: 'right' },
                { key: 'p95', header: 'p95', cell: (r) => `${r.p95} ms`, align: 'right' },
                { key: 'p99', header: 'p99', cell: (r) => `${r.p99} ms`, align: 'right' },
              ]}
            />
          }
        >
          <TimeSeriesChart
            data={sampleSeries}
            x="t"
            series={[{ key: 'p50', label: 'p50' }, { key: 'p95', label: 'p95' }, { key: 'p99', label: 'p99' }]}
            valueFormat={(v) => `${v} ms`}
          />
        </ChartFrame>
      </Section>

      <Section title="Table, filters and pagination" description="Sticky header, sortable columns, rows reachable with Tab and arrow keys; Enter opens the inspector.">
        <FilterBar
          chips={chips}
          onRemove={(key) => (key === 'service' ? setService('all') : setQuery(''))}
          onClear={() => { setService('all'); setQuery(''); }}
        >
          <SearchField value={query} onValueChange={setQuery} placeholder="Search by id" className="w-64" />
          <Select
            label="Service filter"
            value={service}
            onValueChange={setService}
            options={[{ value: 'all', label: 'All services' }, { value: 'PAYMENT', label: 'Payment' }, { value: 'INVENTORY', label: 'Inventory' }]}
          />
        </FilterBar>
        <Table
          className="mt-4"
          caption="Sample transactions"
          columns={columns}
          rows={rows}
          rowKey={(r) => r.id}
          sort={sort}
          onSortChange={setSort}
          selectedKey={selected}
          onRowClick={(r) => { setSelected(r.id); setDrawerOpen(true); }}
          empty={<EmptyState icon={Inbox} title="No transactions match" description="Clear the search to see all rows." />}
        />
        <Pagination page={page} size={5} totalElements={23} onPageChange={setPage} />
      </Section>

      <Section title="Tabs and timeline">
        <Tabs
          label="Transaction detail"
          items={[
            {
              value: 'steps',
              label: 'Steps',
              count: 5,
              content: (
                <Timeline
                  label="Saga steps"
                  items={[
                    { id: '1', title: 'Validate customer', status: 'SUCCEEDED', meta: '18 ms' },
                    { id: '2', title: 'Create order', status: 'SUCCEEDED', meta: '24 ms' },
                    { id: '3', title: 'Authorise payment', status: 'SUCCEEDED', meta: '141 ms' },
                    { id: '4', title: 'Reserve inventory', status: 'FAILED', meta: '302 ms', detail: 'Insufficient stock (permanent failure)' },
                    { id: '5', title: 'Void payment', status: 'COMPENSATED', meta: '36 ms', detail: 'Compensation in reverse order' },
                  ]}
                />
              ),
            },
            { value: 'events', label: 'Events', count: 0, content: <EmptyState icon={Inbox} title="No events yet" description="Events appear once the outbox relay publishes them." /> },
          ]}
        />
      </Section>

      <Section title="Feedback">
        <div className="flex flex-wrap gap-3">
          <Button onClick={() => toast({ title: 'Fault profile saved', description: 'Payment is now DEGRADED.', tone: 'success' })}>Success toast</Button>
          <Button onClick={() => toast({ title: 'Recovery refused', description: 'Compensation has already started.', tone: 'danger' })}>Error toast</Button>
          <Button onClick={() => setDialogOpen(true)}>Open dialog</Button>
          <Button onClick={() => setDrawerOpen(true)}>Open drawer</Button>
        </div>
        <div className="mt-6 grid grid-cols-1 gap-4 lg:grid-cols-2">
          <ErrorPanel
            error={new ApiError(409, 'RECOVERY_NOT_ALLOWED', 'Recovery not allowed', 'The transaction passed its pivot step, so it cannot be compensated.', 'sample-correlation-id')}
            onRetry={() => undefined}
          />
          <div className="flex flex-col gap-3 rounded-panel border border-border bg-surface p-4">
            <Skeleton className="h-4 w-1/3" />
            <Skeleton className="h-3 w-3/4" />
            <Skeleton className="h-3 w-2/3" />
          </div>
        </div>
      </Section>

      <Drawer
        open={drawerOpen}
        onOpenChange={setDrawerOpen}
        title={selected ?? 'Inspector'}
        description="Drawers keep the page in view while showing detail."
        footer={<Button variant="primary" onClick={() => setDrawerOpen(false)}>Done</Button>}
      >
        <SampleNote />
        <p className="mt-3 text-body text-secondary">Transaction detail, events and recovery history open here in Phase 8.</p>
      </Drawer>
      <Dialog
        open={dialogOpen}
        onOpenChange={setDialogOpen}
        title="Compensate this transaction?"
        description="Completed steps are undone in reverse order. This cannot be reversed."
        footer={
          <>
            <Button variant="ghost" onClick={() => setDialogOpen(false)}>Cancel</Button>
            <Button variant="danger" onClick={() => setDialogOpen(false)}>Compensate</Button>
          </>
        }
      >
        {null}
      </Dialog>
    </>
  );
}
