import { StatusBadge, type Tone } from '@/components/ui';

const severityTone: Record<string, Tone> = { CRITICAL: 'danger', HIGH: 'warning', MEDIUM: 'info', LOW: 'neutral' };

export function SeverityBadge({ severity }: { severity: string }) {
  return <StatusBadge status={severity} tone={severityTone[severity] ?? 'neutral'} appearance="tint" />;
}

const alertStatusTone: Record<string, Tone> = { OPEN: 'danger', ACKNOWLEDGED: 'warning', INVESTIGATING: 'info', RESOLVED: 'success' };

export function AlertStatusBadge({ status }: { status: string }) {
  return <StatusBadge status={status} tone={alertStatusTone[status] ?? 'neutral'} />;
}
