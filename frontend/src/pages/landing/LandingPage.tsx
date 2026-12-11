import { lazy, Suspense, useEffect, useRef, useState, type ReactNode } from 'react';
import { Link } from 'react-router';
import { AnimatePresence, motion } from 'motion/react';
import { ArrowDown, ArrowRight } from 'lucide-react';
import { cn } from '@/lib/cn';
import { CHAPTERS, MEASURED, SERVICES, STACK, type Chapter } from './story';

const LandingScene = lazy(() => import('./LandingScene'));

const EASE = [0.22, 1, 0.36, 1] as const;

function webglAvailable() {
  if (typeof WebGLRenderingContext === 'undefined') return false;
  try {
    const canvas = document.createElement('canvas');
    return Boolean(canvas.getContext('webgl2') ?? canvas.getContext('webgl'));
  } catch {
    return false;
  }
}

function usePrefersReducedMotion() {
  const [reduced, setReduced] = useState(() => window.matchMedia('(prefers-reduced-motion: reduce)').matches);
  useEffect(() => {
    const query = window.matchMedia('(prefers-reduced-motion: reduce)');
    const onChange = () => setReduced(query.matches);
    query.addEventListener('change', onChange);
    return () => query.removeEventListener('change', onChange);
  }, []);
  return reduced;
}

/**
 * Public front page: the STRATUM story told in five chapters over one scroll-driven 3D scene.
 * The console itself stays behind sign-in; this page calls no API.
 *
 * `consoleUrl` is where the console links lead: a route of this app, or a full address when the page is hosted on its
 * own (see LandingSite). With null there is no console to link to, so those links are left out.
 */
export function LandingPage({ consoleUrl = '/overview' }: { consoleUrl?: string | null }) {
  const reduced = usePrefersReducedMotion();
  const [webgl] = useState(webglAvailable);
  const story = useRef(0);
  const labels = useRef(new Map<string, HTMLElement>());
  // The free band of the hero (below the buttons, above the footer line), as fractions of the viewport height.
  const stage = useRef({ top: 0.7, bottom: 0.9 });
  const heroActions = useRef<HTMLDivElement>(null);
  const heroFooter = useRef<HTMLDivElement>(null);
  const [active, setActive] = useState<Chapter>('intro');
  const [scrolled, setScrolled] = useState(false);

  useEffect(() => {
    // Story position: chapter i spans [i, i + 1], measured where the chapter crosses the middle of the viewport.
    const measure = () => {
      const mid = window.innerHeight * 0.5;
      let s = 0;
      let current: Chapter = 'intro';
      CHAPTERS.forEach((chapter, i) => {
        const el = document.getElementById(chapter.id);
        if (!el) return;
        const rect = el.getBoundingClientRect();
        if (rect.top <= mid) {
          s = i + Math.min(1, (mid - rect.top) / rect.height);
          current = chapter.id;
        }
      });
      story.current = s;
      // Measured against the sticky hero itself, so it holds wherever the page is scrolled to.
      const hero = heroActions.current?.parentElement?.getBoundingClientRect();
      const actions = heroActions.current?.getBoundingClientRect();
      const footer = heroFooter.current?.getBoundingClientRect();
      if (hero && actions && footer && hero.height > 0) {
        stage.current = { top: (actions.bottom - hero.top) / hero.height + 0.03, bottom: (footer.top - hero.top) / hero.height - 0.02 };
      }
      setActive(current);
      setScrolled(window.scrollY > 24);
    };
    measure();
    void document.fonts?.ready.then(measure);
    window.addEventListener('scroll', measure, { passive: true });
    window.addEventListener('resize', measure);
    return () => {
      window.removeEventListener('scroll', measure);
      window.removeEventListener('resize', measure);
    };
  }, []);

  return (
    <div className="relative min-h-full bg-black text-[#f5f5f7] selection:bg-[#4d8dff]/40" data-theme="dark">
      <Preloader reduced={reduced} />

      {/* The stage: fixed behind the story. Soft light falls from above, like a product shot. */}
      <div className="pointer-events-none fixed inset-0 z-0">
        <div className="absolute inset-0 bg-[radial-gradient(ellipse_70%_55%_at_50%_0%,rgba(77,141,255,0.16),transparent_70%),radial-gradient(ellipse_50%_40%_at_85%_100%,rgba(142,128,245,0.10),transparent_70%)]" />
        {webgl && (
          <Suspense fallback={null}>
            <LandingScene story={story} labels={labels} stage={stage} reduced={reduced} />
          </Suspense>
        )}
        <div className="absolute inset-0 overflow-hidden">
          {SERVICES.map((name) => (
            <span
              key={name}
              ref={(el) => void (el ? labels.current.set(name, el) : labels.current.delete(name))}
              className="absolute top-0 left-0 text-[12px] font-medium tracking-wide whitespace-nowrap text-white/70 opacity-0"
            >
              {name}
            </span>
          ))}
          <span
            ref={(el) => void (el ? labels.current.set('Kafka', el) : labels.current.delete('Kafka'))}
            className="absolute top-0 left-0 text-[11px] font-semibold tracking-[0.2em] text-[#8fb4ff] uppercase opacity-0"
          >
            Kafka
          </span>
        </div>
      </div>

      <TopBar active={active} scrolled={scrolled} consoleUrl={consoleUrl} />

      <main className="relative z-10">
        <section id="intro" aria-labelledby="intro-title" className="relative h-[170vh]">
          <div className="sticky top-0 flex h-screen flex-col items-center px-6 pt-[17vh] text-center">
            <motion.p
              initial={{ opacity: 0, y: 12 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 0.9, delay: 0.2, ease: EASE }}
              className="text-[13px] font-medium tracking-[0.28em] text-white/55 uppercase"
            >
              Transaction orchestration
            </motion.p>
            <motion.h1
              id="intro-title"
              initial={{ opacity: 0, y: 24 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 1.1, delay: 0.3, ease: EASE }}
              className="mt-6 text-[clamp(44px,7.6vw,112px)] leading-[0.96] font-semibold tracking-[-0.045em]"
            >
              Every transaction,
              <br />
              <span className="font-accent">accounted for.</span>
            </motion.h1>
            <motion.p
              initial={{ opacity: 0, y: 16 }}
              animate={{ opacity: 1, y: 0 }}
              transition={{ duration: 1, delay: 0.5, ease: EASE }}
              className="mt-7 max-w-[38rem] text-[clamp(16px,1.5vw,19px)] leading-relaxed text-white/60"
            >
              STRATUM runs multi-step business transactions as Sagas, publishes every change through a transactional outbox, and
              recovers from failure on its own.
            </motion.p>
            <motion.div
              ref={heroActions}
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              transition={{ duration: 1, delay: 0.8 }}
              className="mt-9 flex flex-wrap items-center justify-center gap-3"
            >
              {consoleUrl && <PrimaryLink to={consoleUrl}>Open the console</PrimaryLink>}
              <a href="#flow" className="inline-flex h-11 items-center gap-2 rounded-full px-5 text-[15px] text-white/75 transition-colors hover:text-white">
                See how it works <ArrowDown className="size-4" aria-hidden />
              </a>
            </motion.div>
            <div ref={heroFooter} className="absolute bottom-8 left-0 flex w-full items-end justify-between px-6 text-[11px] font-medium tracking-[0.2em] text-white/40 uppercase sm:px-10">
              <span>(00)</span>
              <span className="flex items-center gap-2">
                Scroll <span className="block h-6 w-px animate-pulse bg-white/40" />
              </span>
              <span className="hidden sm:inline">Simulated services, real engineering</span>
            </div>
          </div>
        </section>

        <StoryChapter
          id="flow"
          index="01"
          eyebrow="Flow"
          title={<>Five services.<br /><span className="font-accent">One Saga.</span></>}
          height="h-[210vh]"
        >
          <p>
            An order validates the customer, creates the order, authorises payment, reserves stock and sends a confirmation. Each step
            is a checkpoint in PostgreSQL, so a crash in the middle resumes where it stopped.
          </p>
          <ol className="mt-8 hidden space-y-2.5 text-[14px] text-white/55 xl:block">
            {SERVICES.map((name, i) => (
              <li key={name} className="flex items-baseline gap-4">
                <span className="w-6 font-mono text-[12px] text-white/35 tabular-nums">0{i + 1}</span>
                {name}
              </li>
            ))}
          </ol>
        </StoryChapter>

        <StoryChapter
          id="failure"
          index="02"
          eyebrow="Failure"
          title={<>When payment fails,<br /><span className="font-accent">everything unwinds.</span></>}
          height="h-[230vh]"
        >
          <p>
            Completed steps are compensated in reverse order: the order is cancelled and the customer released, and the reason is kept
            with the transaction. Retries, timeouts and circuit breakers decide what is worth another try.
          </p>
          <div className="mt-8 flex flex-wrap gap-2 text-[12px] font-medium">
            <Pill tone="danger">Payment declined</Pill>
            <Pill tone="warning">Compensating</Pill>
            <Pill tone="muted">Nothing left half-done</Pill>
          </div>
        </StoryChapter>

        <StoryChapter
          id="events"
          index="03"
          eyebrow="Events"
          title={<>Written once.<br /><span className="font-accent">Delivered for certain.</span></>}
          height="h-[190vh]"
        >
          <p>
            Every state change is committed together with its event in one database transaction, then relayed to Kafka by the outbox.
            Consumers are idempotent, so a redelivered event never takes effect twice.
          </p>
        </StoryChapter>

        {/* Below xl the figures scroll past instead of staying put, so leave a screen of room after them for the closing stack. */}
        <section id="measured" aria-labelledby="measured-title" className="relative min-h-[190vh] pb-[90vh] xl:h-[190vh] xl:pb-0">
          <div className="flex min-h-screen flex-col justify-center px-6 py-24 sm:px-10 xl:sticky xl:top-0 lg:px-16">
            <Reveal>
              <ChapterIndex index="04" label="Measured" />
              <h2 id="measured-title" className="mt-5 max-w-[16ch] text-[clamp(36px,5.4vw,80px)] leading-[1] font-semibold tracking-[-0.04em]">
                Numbers we <span className="font-accent">measured,</span> not promised.
              </h2>
            </Reveal>
            <div className="mt-14 grid grid-cols-1 gap-px overflow-hidden rounded-[22px] border border-white/10 bg-white/10 sm:grid-cols-2 lg:grid-cols-4">
              {MEASURED.map((m, i) => (
                <Reveal key={m.label} delay={0.08 * i} className="bg-black/70 p-7 backdrop-blur-xl">
                  <p className="text-[clamp(40px,4.2vw,60px)] leading-none font-semibold tracking-[-0.04em] tabular-nums">
                    {m.value}
                    <span className="ml-1 text-[0.45em] font-medium tracking-normal text-white/50">{m.unit}</span>
                  </p>
                  <p className="mt-5 text-[15px] font-medium text-white/85">{m.label}</p>
                  <p className="mt-1 text-[13px] text-white/45">{m.detail}</p>
                </Reveal>
              ))}
            </div>
            <p className="mt-6 max-w-[60ch] text-[12px] leading-relaxed text-white/40">
              Measured on 10 December 2026 with k6 and scripted failure drills, on one 4 vCPU virtual machine with single-node PostgreSQL,
              Redis and Kafka. Not production hardware. 116 backend and 47 console tests run on every change.
            </p>
          </div>
        </section>

        <Marquee />

        {consoleUrl && (
          <section aria-labelledby="cta-title" className="relative bg-black px-6 py-[22vh] text-center">
            <Reveal>
              <h2 id="cta-title" className="text-[clamp(44px,7vw,104px)] leading-[0.98] font-semibold tracking-[-0.045em]">
                See it <span className="font-accent">run.</span>
              </h2>
              <p className="mx-auto mt-6 max-w-[34rem] text-[17px] leading-relaxed text-white/60">
                Live transactions, a three-dimensional topology, fault injection and recovery, in one calm console.
              </p>
              <div className="mt-10 flex justify-center">
                <PrimaryLink to={consoleUrl}>Open the console</PrimaryLink>
              </div>
            </Reveal>
          </section>
        )}

        <footer className="relative border-t border-white/10 bg-black px-6 py-10 text-[12px] text-white/40 sm:px-10">
          <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
            <span className="font-semibold tracking-[0.24em] text-white/70">STRATUM</span>
            <span className="max-w-[62ch]">
              Downstream services are simulated in-process. STRATUM does not connect to a real payment processor, CRM or warehouse.
            </span>
            <a href="#intro" className="text-white/60 transition-colors hover:text-white">
              Back to top ↑
            </a>
          </div>
        </footer>
      </main>
    </div>
  );
}

function TopBar({ active, scrolled, consoleUrl }: { active: Chapter; scrolled: boolean; consoleUrl: string | null }) {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const id = window.setInterval(() => setNow(new Date()), 15_000);
    return () => window.clearInterval(id);
  }, []);
  return (
    <header
      className={cn(
        'fixed inset-x-0 top-0 z-30 transition-[background-color,backdrop-filter,border-color] duration-500',
        scrolled ? 'border-b border-white/[0.06] bg-black/55 backdrop-blur-2xl backdrop-saturate-150' : 'border-b border-transparent',
      )}
    >
      <div className="flex h-14 items-center justify-between px-6 sm:px-10">
        <a href="#intro" className="flex items-center gap-2.5 text-[13px] font-semibold tracking-[0.26em]">
          <Mark /> STRATUM
        </a>
        <nav aria-label="Chapters" className="hidden items-center gap-7 md:flex">
          {CHAPTERS.slice(1).map((c) => (
            <a
              key={c.id}
              href={`#${c.id}`}
              aria-current={active === c.id ? 'true' : undefined}
              className={cn('text-[12px] transition-colors', active === c.id ? 'text-white' : 'text-white/50 hover:text-white/85')}
            >
              <span className="mr-1.5 font-mono text-[10px] text-white/35">{c.index}</span>
              {c.nav}
            </a>
          ))}
        </nav>
        <div className="flex items-center gap-5">
          <time className="hidden font-mono text-[11px] text-white/40 tabular-nums sm:block" dateTime={now.toISOString()}>
            {now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
          </time>
          {consoleUrl && (
            <ConsoleLink
              to={consoleUrl}
              className="inline-flex h-8 items-center rounded-full bg-white px-4 text-[12px] font-medium text-black transition-transform active:scale-[0.97]"
            >
              Console
            </ConsoleLink>
          )}
        </div>
      </div>
    </header>
  );
}

function StoryChapter({
  id, index, eyebrow, title, height, children,
}: {
  id: Chapter;
  index: string;
  eyebrow: string;
  title: ReactNode;
  height: string;
  children: ReactNode;
}) {
  const section = useRef<HTMLElement>(null);
  const panel = useRef<HTMLDivElement>(null);
  useEffect(() => {
    // Narrow screens: the copy sits above the scene, so it fades in only as it settles at the top.
    // While a chapter is still sliding up from below, its text would otherwise pass over the 3D blocks.
    const update = () => {
      const el = section.current;
      const p = panel.current;
      if (!el || !p) return;
      if (window.innerWidth >= 1280) return void (p.style.opacity = '');
      const top = el.getBoundingClientRect().top;
      p.style.opacity = String(Math.min(1, Math.max(0, 1 - top / (window.innerHeight * 0.08))) ** 2);
    };
    update();
    window.addEventListener('scroll', update, { passive: true });
    window.addEventListener('resize', update);
    return () => {
      window.removeEventListener('scroll', update);
      window.removeEventListener('resize', update);
    };
  }, []);
  return (
    <section ref={section} id={id} aria-labelledby={`${id}-title`} className={cn('relative', height)}>
      {/* Text holds still on the left while the scene plays out on the right. */}
      <div ref={panel} className="sticky top-0 flex h-screen items-start px-6 pt-24 sm:px-10 lg:px-16 xl:items-center xl:pt-0">
        {/* A soft shade on the text side keeps the copy readable wherever the scene moves (above it on narrow screens). */}
        <div aria-hidden className="pointer-events-none absolute inset-x-0 top-0 h-[62%] bg-gradient-to-b from-black/90 via-black/60 to-transparent xl:inset-y-0 xl:h-full xl:w-[55%] xl:bg-gradient-to-r" />
        <Reveal className="relative max-w-[30rem]">
          <ChapterIndex index={index} label={eyebrow} />
          <h2 id={`${id}-title`} className="mt-5 text-[clamp(36px,4.6vw,68px)] leading-[1.02] font-semibold tracking-[-0.04em]">
            {title}
          </h2>
          <div className="mt-7 text-[17px] leading-relaxed text-white/60">{children}</div>
        </Reveal>
      </div>
    </section>
  );
}

function ChapterIndex({ index, label }: { index: string; label: string }) {
  return (
    <p className="flex items-center gap-3 text-[12px] font-medium tracking-[0.22em] text-white/45 uppercase">
      <span className="font-mono tracking-normal text-white/35">({index})</span>
      {label}
    </p>
  );
}

function Reveal({ children, delay = 0, className }: { children: ReactNode; delay?: number; className?: string }) {
  return (
    <motion.div
      initial={{ opacity: 0, y: 28 }}
      whileInView={{ opacity: 1, y: 0 }}
      viewport={{ once: false, amount: 0.35 }}
      transition={{ duration: 0.9, delay, ease: EASE }}
      className={className}
    >
      {children}
    </motion.div>
  );
}

/** A route inside this app, or a plain link when the console lives at another address. */
function ConsoleLink({ to, className, children }: { to: string; className: string; children: ReactNode }) {
  return /^https?:/.test(to) ? <a href={to} className={className}>{children}</a> : <Link to={to} className={className}>{children}</Link>;
}

function PrimaryLink({ to, children }: { to: string; children: ReactNode }) {
  return (
    <ConsoleLink
      to={to}
      className="group inline-flex h-11 items-center gap-2 rounded-full bg-white px-6 text-[15px] font-medium text-black transition-transform active:scale-[0.97]"
    >
      {children}
      <ArrowRight className="size-4 transition-transform duration-300 group-hover:translate-x-0.5" aria-hidden />
    </ConsoleLink>
  );
}

function Pill({ tone, children }: { tone: 'danger' | 'warning' | 'muted'; children: ReactNode }) {
  const tones = {
    danger: 'border-[#e5766a]/35 bg-[#e5766a]/10 text-[#f0a198]',
    warning: 'border-[#e2a64b]/35 bg-[#e2a64b]/10 text-[#efc27e]',
    muted: 'border-white/15 bg-white/5 text-white/60',
  };
  return <span className={cn('rounded-full border px-3 py-1.5', tones[tone])}>{children}</span>;
}

function Marquee() {
  const row = [...STACK, ...STACK];
  return (
    <div aria-label="Technology" className="relative overflow-hidden border-y border-white/10 bg-black py-7">
      <div className="landing-marquee flex w-max gap-10 text-[clamp(20px,2.4vw,32px)] font-medium tracking-[-0.02em] whitespace-nowrap text-white/70">
        {row.map((name, i) => (
          <span key={`${name}-${i}`} aria-hidden={i >= STACK.length} className="flex items-center gap-10">
            {name}
            <span className="text-[0.6em] text-[#4d8dff]">✦</span>
          </span>
        ))}
      </div>
    </div>
  );
}

function Mark() {
  return (
    <svg width="18" height="18" viewBox="0 0 18 18" aria-hidden>
      <rect x="2" y="2.5" width="14" height="3" rx="1.5" fill="#f5f5f7" />
      <rect x="2" y="7.5" width="14" height="3" rx="1.5" fill="#f5f5f7" opacity="0.65" />
      <rect x="2" y="12.5" width="14" height="3" rx="1.5" fill="#4d8dff" />
    </svg>
  );
}

/** A short counter while the scene loads, once per browser session. Skipped when motion is reduced. */
function Preloader({ reduced }: { reduced: boolean }) {
  const [count, setCount] = useState(0);
  const [done, setDone] = useState(() => reduced || sessionStorage.getItem('stratum.intro') === 'seen');
  useEffect(() => {
    if (done) return;
    const start = performance.now();
    let frame = 0;
    const tick = (t: number) => {
      const k = Math.min(1, (t - start) / 1400);
      setCount(Math.round(100 * (1 - (1 - k) ** 3)));
      if (k < 1) frame = requestAnimationFrame(tick);
      else
        window.setTimeout(() => {
          sessionStorage.setItem('stratum.intro', 'seen');
          setDone(true);
        }, 250);
    };
    frame = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(frame);
  }, [done]);
  return (
    <AnimatePresence>
      {!done && (
        <motion.div
          key="preloader"
          exit={{ y: '-100%' }}
          transition={{ duration: 0.9, ease: [0.76, 0, 0.24, 1] }}
          className="fixed inset-0 z-50 flex flex-col justify-between bg-black p-6 sm:p-10"
          aria-hidden
        >
          <span className="flex items-center gap-2.5 text-[13px] font-semibold tracking-[0.26em]">
            <Mark /> STRATUM
          </span>
          <div className="flex items-end justify-between">
            <span className="text-[13px] text-white/45">Preparing the stage</span>
            <span className="text-[clamp(64px,12vw,168px)] leading-none font-semibold tracking-[-0.05em] tabular-nums">
              {String(count).padStart(3, '0')}
              <span className="text-white/35">%</span>
            </span>
          </div>
        </motion.div>
      )}
    </AnimatePresence>
  );
}
