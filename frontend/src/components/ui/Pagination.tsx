import { ChevronLeft, ChevronRight } from 'lucide-react';
import { formatNumber } from '@/lib/format';
import { IconButton } from './Button';

/** Matches the API's page envelope (zero-based page index). */
export function Pagination({
  page, size, totalElements, onPageChange,
}: { page: number; size: number; totalElements: number; onPageChange: (page: number) => void }) {
  const totalPages = Math.max(1, Math.ceil(totalElements / size));
  const from = totalElements === 0 ? 0 : page * size + 1;
  const to = Math.min(totalElements, (page + 1) * size);
  return (
    <nav aria-label="Pagination" className="flex items-center justify-between gap-4 py-3">
      <p className="tnum text-caption text-secondary">
        {totalElements === 0 ? 'No results' : `${formatNumber(from)}–${formatNumber(to)} of ${formatNumber(totalElements)}`}
      </p>
      <div className="flex items-center gap-1">
        <IconButton label="Previous page" disabled={page <= 0} onClick={() => onPageChange(page - 1)}>
          <ChevronLeft />
        </IconButton>
        <span className="tnum px-2 text-caption text-secondary">
          {page + 1} / {totalPages}
        </span>
        <IconButton label="Next page" disabled={page + 1 >= totalPages} onClick={() => onPageChange(page + 1)}>
          <ChevronRight />
        </IconButton>
      </div>
    </nav>
  );
}
