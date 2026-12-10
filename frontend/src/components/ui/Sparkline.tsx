import { useId } from 'react';

export interface SparklineProps {
  values: number[];
  width?: number;
  height?: number;
  /** CSS colour; defaults to the accent token. */
  color?: string;
  label: string;
}

/** A tiny trend line in plain SVG (no chart library) for table cells and metric strips. */
export function Sparkline({ values, width = 96, height = 24, color = 'var(--accent)', label }: SparklineProps) {
  const gradientId = 'spark-' + useId().replace(/[^a-zA-Z0-9_-]/g, '');
  if (values.length < 2) {
    return <svg role="img" aria-label={`${label}: not enough data`} width={width} height={height} />;
  }
  const min = Math.min(...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  const step = width / (values.length - 1);
  const points = values.map((v, i) => [i * step, height - 2 - ((v - min) / span) * (height - 4)] as const);
  const line = points.map(([x, y], i) => `${i === 0 ? 'M' : 'L'}${x.toFixed(1)},${y.toFixed(1)}`).join(' ');
  const area = `${line} L${width},${height} L0,${height} Z`;
  return (
    <svg role="img" aria-label={`${label}: from ${values[0]} to ${values[values.length - 1]}`} width={width} height={height} viewBox={`0 0 ${width} ${height}`}>
      <defs>
        <linearGradient id={gradientId} x1="0" x2="0" y1="0" y2="1">
          <stop offset="0%" stopColor={color} stopOpacity={0.18} />
          <stop offset="100%" stopColor={color} stopOpacity={0} />
        </linearGradient>
      </defs>
      <path d={area} fill={`url(#${gradientId})`} />
      <path d={line} fill="none" stroke={color} strokeWidth={1.5} strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}
