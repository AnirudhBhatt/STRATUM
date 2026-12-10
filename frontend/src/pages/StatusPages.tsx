import { Link } from 'react-router';
import { Compass, ShieldOff } from 'lucide-react';
import { buttonClasses, EmptyState } from '@/components/ui';

export function ForbiddenPage() {
  return (
    <EmptyState
      icon={ShieldOff}
      title="Your role cannot open this page"
      description="Ask an administrator if you need access."
      action={
        <Link to="/overview" className={buttonClasses('secondary')}>
          Go to overview
        </Link>
      }
    />
  );
}

export function NotFoundPage() {
  return (
    <EmptyState
      icon={Compass}
      title="Nothing lives at this address"
      description="The page may have moved, or the link is mistyped."
      action={
        <Link to="/overview" className={buttonClasses('secondary')}>
          Go to overview
        </Link>
      }
    />
  );
}
