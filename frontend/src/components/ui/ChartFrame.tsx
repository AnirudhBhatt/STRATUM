import { useState, type ReactNode } from 'react';
import { CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { cn } from '@/lib/cn';
import { Segmented } from './Segmented';

/** Categorical series colours in fixed order (tokens.css). Colour follows the series, never its rank. */
export const seriesColors = ['var(--series-1)', 'var(--series-2)', 'var(--series-3)', 'var(--series-4)'] as const;

export interface LegendItem {
  label: string;
  color: string;
}

export interface ChartFrameProps {
  /** Says what the chart shows, not a conclusion. */
  title: string;
  description?: ReactNode;
  legend?: LegendItem[];
  actions?: ReactNode;
  /** The same data as a table; offered through a Chart/Table switch for screen readers and exact values. */
  table?: ReactNode;
  caveat?: ReactNode;
  children: ReactNode;
  className?: string;
}

export function ChartFrame({ title, description, legend, actions, table, caveat, children, className }: ChartFrameProps) {
  const [view, setView] = useState<'chart' | 'table'>('chart');
  return (
    <section className={cn('rounded-panel border border-border bg-surface p-5', className)} aria-label={title}>
      <header className="mb-4 flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="text-headline text-primary">{title}</h3>
          {description && <p className="mt-0.5 text-caption text-secondary">{description}</p>}
        </div>
        <div className="flex items-center gap-2">
          {actions}
          {table && (
            <Segmented
              label={`${title} view`}
              value={view}
              onValueChange={setView}
              options={[{ value: 'chart', label: 'Chart' }, { value: 'table', label: 'Table' }]}
            />
          )}
        </div>
      </header>
      {legend && legend.length > 1 && view === 'chart' && (
        <ul className="mb-3 flex flex-wrap gap-4" aria-label="Legend">
          {legend.map((item) => (
            <li key={item.label} className="flex items-center gap-1.5 text-caption text-secondary">
              <span aria-hidden className="h-0.5 w-3 rounded-full" style={{ background: item.color }} />
              {item.label}
            </li>
          ))}
        </ul>
      )}
      {view === 'chart' ? children : table}
      {caveat && <p className="mt-3 text-caption text-tertiary">{caveat}</p>}
    </section>
  );
}

/** Shared glass tooltip: values in text ink, the colour swatch carries identity. */
export interface ChartTooltipProps {
  active?: boolean;
  label?: unknown;
  payload?: ReadonlyArray<{ dataKey?: unknown; name?: unknown; value?: unknown; color?: string }>;
  labelFormat?: (label: unknown) => string;
  valueFormat?: (v: number) => string;
}

export function ChartTooltip({ active, payload, label, labelFormat, valueFormat }: ChartTooltipProps) {
  if (!active || !payload?.length) return null;
  return (
    <div className="glass min-w-36 rounded-panel border border-border-strong px-3 py-2 shadow-raised">
      <p className="mb-1 text-caption text-secondary">{labelFormat ? labelFormat(label) : String(label)}</p>
      <ul className="space-y-0.5">
        {payload.map((entry) => (
          <li key={String(entry.dataKey)} className="flex items-center justify-between gap-4 text-callout">
            <span className="flex items-center gap-1.5 text-secondary">
              <span aria-hidden className="size-2 rounded-full" style={{ background: entry.color }} />
              {String(entry.name)}
            </span>
            <span className="tnum text-primary">
              {typeof entry.value === 'number' ? (valueFormat ? valueFormat(entry.value) : entry.value) : '—'}
            </span>
          </li>
        ))}
      </ul>
    </div>
  );
}

export interface TimeSeries {
  key: string;
  label: string;
}

export interface TimeSeriesChartProps {
  data: Record<string, number | string | null>[];
  /** Key of the x value (ISO timestamp or epoch ms). */
  x: string;
  series: TimeSeries[];
  height?: number;
  valueFormat?: (v: number) => string;
  timeFormat?: (v: unknown) => string;
  /** Draw a marker on each point. Use when the series has gaps, so an isolated value is still visible. */
  dots?: boolean;
}

const defaultTime = (v: unknown) =>
  new Date(v as string | number).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });

/** Line chart for change over time: 2 px lines, recessive grid, crosshair with shared tooltip. One y-axis only. */
export function TimeSeriesChart({ data, x, series, height = 220, valueFormat, timeFormat = defaultTime, dots = false }: TimeSeriesChartProps) {
  return (
    <div style={{ height }}>
      <ResponsiveContainer width="100%" height="100%">
        <LineChart data={data} margin={{ top: 4, right: 8, bottom: 0, left: 0 }}>
          <CartesianGrid vertical={false} stroke="var(--border)" />
          <XAxis
            dataKey={x}
            tickFormatter={timeFormat}
            tick={{ fill: 'var(--text-tertiary)', fontSize: 11 }}
            axisLine={false}
            tickLine={false}
            minTickGap={32}
          />
          <YAxis
            tickFormatter={valueFormat}
            tick={{ fill: 'var(--text-tertiary)', fontSize: 11 }}
            axisLine={false}
            tickLine={false}
            width={60}
          />
          <Tooltip
            cursor={{ stroke: 'var(--border-strong)', strokeWidth: 1 }}
            content={(props) => (
              <ChartTooltip active={props.active} label={props.label} payload={props.payload} labelFormat={timeFormat} valueFormat={valueFormat} />
            )}
            isAnimationActive={false}
          />
          {series.slice(0, seriesColors.length).map((s, i) => (
            <Line
              key={s.key}
              dataKey={s.key}
              name={s.label}
              type="monotone"
              stroke={seriesColors[i]}
              strokeWidth={2}
              dot={dots ? { r: 4, strokeWidth: 2, stroke: 'var(--surface)', fill: seriesColors[i] } : false}
              activeDot={{ r: 4, strokeWidth: 2, stroke: 'var(--surface)' }}
              connectNulls={false}
              isAnimationActive={false}
            />
          ))}
        </LineChart>
      </ResponsiveContainer>
    </div>
  );
}
