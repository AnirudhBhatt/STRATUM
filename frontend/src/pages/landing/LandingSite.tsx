import { MotionConfig } from 'motion/react';
import { LandingPage } from './LandingPage';

function consoleAt(demoUrl: string | undefined) {
  if (!demoUrl || !/^https?:\/\//.test(demoUrl) || !URL.canParse(demoUrl)) return null;
  return new URL('/overview', demoUrl).href;
}

/** The front page on its own, for a static host: no router, no session, no API. `demoUrl` is a running STRATUM stack. */
export function LandingSite({ demoUrl }: { demoUrl?: string }) {
  return (
    <MotionConfig reducedMotion="user">
      <LandingPage consoleUrl={consoleAt(demoUrl)} />
    </MotionConfig>
  );
}
