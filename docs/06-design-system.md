# 06 · STRATUM design direction

> Complex infrastructure. Effortless experience.

## Character

Calm, precise, spatial. STRATUM should feel like an instrument, not a control room: quiet surfaces, one accent at a time, and numbers that are easy to read at a glance. Colour carries meaning (state), never decoration.

Three principles decide every layout question:

1. **One focal point per page.** Each page has a single primary visual (a timeline, a topology, a chart). Everything else is supporting detail in calm type.
2. **Data before chrome.** No card is added unless it groups something. Metrics sit in a single typographic strip, not a row of identical boxes.
3. **State is the only loud thing.** Neutral by default; colour appears where something failed, recovered or needs attention.

## Typography

Stack: `-apple-system, BlinkMacSystemFont, "SF Pro Text", "Inter", system-ui, sans-serif`. SF Pro renders from the operating system on Apple devices (it is not bundled, which respects its licence). Inter variable is self-hosted for everyone else. Numerals use `font-variant-numeric: tabular-nums` so changing values never jitter. Monospace (`"SF Mono", "JetBrains Mono", ui-monospace`) only for ids and payloads.

| Token | Size / line | Weight | Tracking | Use |
|---|---|---|---|---|
| display | 40 / 44 | 600 | -0.025em | Page title |
| title | 24 / 30 | 600 | -0.015em | Section title, drawer title |
| headline | 17 / 24 | 600 | -0.01em | Card / panel heading |
| body | 14 / 21 | 400 | -0.005em | Default text |
| callout | 13 / 18 | 500 | 0 | Table cells, controls |
| caption | 12 / 16 | 500 | 0.01em | Metadata, labels |
| micro | 11 / 14 | 600 | 0.04em uppercase | Column headers, overlines (sparingly) |
| metric-xl | 44 / 48 | 500 | -0.03em | Hero numbers (one per page) |
| metric | 22 / 26 | 500 | -0.02em | Inline metric strip |

## Colour

Two separately tuned themes. The light theme is warm paper with graphite ink, not an inversion of the dark one.

| Role | Dark | Light |
|---|---|---|
| canvas | `#0A0C10` midnight graphite | `#F7F6F3` warm white |
| canvas-raised | `#0E1320` deep navy | `#FFFFFF` |
| surface | `#14171F` | `#FFFFFF` |
| surface-subtle | `#1A1E28` | `#F1F0EC` |
| glass | `rgba(20,23,31,0.72)` + blur 24 px, saturate 140% | `rgba(255,255,255,0.78)` + blur 24 px |
| border | `rgba(255,255,255,0.07)` | `rgba(28,29,33,0.08)` |
| border-strong | `rgba(255,255,255,0.12)` | `rgba(28,29,33,0.14)` |
| text-primary | `#F3F1EC` warm white | `#1B1C20` graphite |
| text-secondary | `#9DA3AE` muted silver | `#62656D` |
| text-tertiary | `#6B717C` | `#8E9098` |
| accent | `#4D8DFF` electric blue | `#2563EB` |
| accent-violet | `#8E80F5` | `#6D5BD0` |
| success | `#3BB287` muted emerald | `#16865A` |
| warning | `#E2A64B` soft amber | `#A86A12` |
| danger | `#E5766A` restrained coral | `#C9483A` |

Status colours appear as a 6 px dot plus text, or as a 10% tint fill behind text. Never as a glowing border. Gradients are limited to two places: the canvas's faint top-down navy wash in dark mode and the topology's ambient lighting.

## Space, shape, depth

* 4 px base grid. Steps: 4, 8, 12, 16, 20, 24, 32, 40, 56, 80.
* Page gutter 40 px (≥1280 px), 24 px (tablet), 16 px (mobile). Content max-width 1440 px.
* Radii: 6 px controls, 10 px panels and table containers, 14 px drawers and modals, 999 px pills. Nothing else.
* Shadows (dark): `0 1px 0 rgba(255,255,255,0.04) inset, 0 8px 24px rgba(0,0,0,0.35)`. Shadows (light): `0 1px 2px rgba(16,17,20,0.05), 0 8px 24px rgba(16,17,20,0.06)`.
* Glass is reserved for floating layers only: the top bar, the command palette, drawers, tooltips, and the topology inspector. Page content sits on solid surfaces.

## Layout

* **Sidebar** 224 px, collapsible to 64 px, solid `canvas`, no border, icons 16 px at 1.5 stroke (Lucide). Sections: Overview, Transactions, Topology, Events, Services, Alerts, Analytics, then Audit and Administration separated by space, not a rule.
* **Top bar** 52 px glass, holds breadcrumb, ⌘K command search, environment badge (`Simulated services` pill), theme switch, user menu.
* **Page header**: display title, one-line description in secondary text, actions right-aligned.
* **Inspector drawers** slide from the right (480 px) for detail without losing context: alerts, events, service nodes.

## Components (Phase 7 inventory)

Button (primary, secondary, ghost, danger; 32 and 36 px), IconButton, Input, Search, Select (Radix), Segmented control, Tabs, Table (sticky header, row hover, keyboard focus), StatusBadge, Metric strip, Sparkline, Chart frame (Recharts with shared tooltip), Timeline, Drawer, Dialog, Tooltip, Toast, Empty state, Skeleton, Error panel, Pagination, Filter bar with chips, Command palette.

## Chart colours

Series take fixed slots in order and keep them when filters change: slot 1 blue (the accent), 2 orange, 3 teal, 4 violet. Each theme has its own steps (`--series-1…4` in tokens.css), checked for colour-vision separation and 3:1 contrast against its surface. A chart shows at most four series; more fold into "Other" or become small multiples. One y-axis per chart. Two or more series get a legend, every chart offers a table view, and status colours are never used as series colours.

## Implementation (Phase 7)

| Piece | Where |
|---|---|
| Tokens, type scale, glass utility | `frontend/src/styles/tokens.css`, `index.css` |
| Components | `frontend/src/components/ui/` (Button, IconButton, Input, SearchField, Select, Segmented, Tabs, Table, StatusBadge, MetricStrip, Sparkline, ChartFrame and TimeSeriesChart, Timeline, Drawer, Dialog, Tooltip, Toast, EmptyState, Skeleton, ErrorPanel, Pagination, FilterBar, CommandPalette) |
| Shell | `frontend/src/components/shell/` (sidebar, top bar, page header, navigation filtered by permission) |
| Reference page | `/design-system` in the running console |

Libraries: React 19, React Router 7, TanStack Query 5, Tailwind 4, Motion, Radix primitives, cmdk, Lucide, Recharts, Inter (self-hosted). `StatusBadge` maps every status the API returns (transactions, steps, services, circuits, events) to a tone, so pages never pick colours themselves.

## Motion

* Easing: `cubic-bezier(0.22, 1, 0.36, 1)` for entrances; `cubic-bezier(0.4, 0, 0.2, 1)` for state changes.
* Durations: 120 ms hover/press, 200 ms small transitions, 320 ms drawers and page transitions, 600–900 ms topology camera moves.
* Page transition: 8 px rise + fade. Press: scale 0.98. No bounce, no spring overshoot.
* `prefers-reduced-motion`: transitions become 0–80 ms opacity only; topology camera stops auto-orbit and particles become static path highlights.

## Signature experience: 3D topology

* Composition: the Orchestration Engine sits at the centre, slightly raised. Synchronous services (Customer, Order, Payment, Inventory) form a shallow arc in front; asynchronous services (Notification, Analytics) sit behind, across Kafka, which is drawn as a thin luminous plane, not a node.
* Nodes: rounded capsules of frosted glass (`MeshTransmissionMaterial`, low chromatic aberration), a soft emissive ring whose hue is the health state, a label rendered as crisp HTML (drei `Html`) so text stays sharp.
* Edges: Catmull-Rom tubes at 0.6 opacity. Synchronous edges solid, asynchronous edges dashed.
* Particles: real events from `/services/topology` and `/events`, travelling along edges. Failed calls show a brief coral pulse at the target node.
* Lighting: one key area light, cool blue fill from the left, faint violet rim from behind, environment map for reflections. No bloom on text.
* Camera: slow idle drift (off with reduced motion), orbit within clamped angles, click a node to ease into it and open the inspector; "Follow transaction" animates the path step by step using the transaction's real step timings.
* 2D alternative: the same graph as an SVG layout with identical colours and interactions, chosen automatically when WebGL is unavailable or by the user.

### As built (Phase 9)

* `frontend/src/pages/topology/`: `model.ts` (data, traffic rules, follow-a-transaction), `TopologyView2D.tsx` (SVG), `TopologyView3D.tsx` (React Three Fiber, loaded only when the 3D view is shown), `TopologyPage.tsx`.
* Nodes are clear-coated, frosted `MeshPhysicalMaterial` capsules rather than `MeshTransmissionMaterial`: a transmission material has only the transparent canvas behind it to refract, and rendered as near-black capsules.
* Reflections come from local `Lightformer`s, not a downloaded HDR, so the scene makes no network request.
* Labels are ordinary DOM buttons over the canvas, moved every frame to their nodes' projected positions. They are sharp, focusable and announced with status, circuit, recent calls and whether the service is simulated. (drei's `Html` was dropped: it unmounts its own React roots during render and logs errors under React 19.)
* Traffic is recorded traffic only. Gateway edges replay each service's call rate and error share from its last 15 s window, capped at 8 particles a second. Kafka edges show one particle per event a consumer recorded since the last poll; history is not replayed. Roles without event access see quiet Kafka edges and are told why.
* The idle drift stops while the pointer or keyboard focus is in the scene, so labels hold still to be clicked. Selecting a node eases the camera towards it and opens the glass inspector.
* "Follow a transaction" replays a real transaction: forward steps in order with their recorded durations (stretched to at least 0.45 s so short steps stay visible), then the undo in reverse order. Compensation durations are not recorded, and the panel says "not timed".
* With reduced motion: no drift, no particles, no camera easing; edges that carried calls in the last window are drawn heavier instead. The 2D view is chosen automatically when WebGL is unavailable, and the user's choice of view is remembered.

## Front page (landing)

The public page at `/` tells the STRATUM story in five numbered chapters, (00) to (04), over one scroll-driven 3D scene (`frontend/src/pages/landing/`).

* **Look:** black stage, soft light from above, very large tight headlines with one italic serif phrase each, numbered chapter markers, a technology marquee and a white pill call to action. It is always dark, whatever the console theme.
* **Scene:** five graphite capsules, one per Saga step. The scroll arranges them as a stack (intro), runs an order through them (Flow), fails it at payment and unwinds it in amber (Failure), streams events down into a band of light for Kafka (Events), then folds them back into a stack (Measured). The scroll position is damped in the render loop, so the scene glides without a scroll library.
* **Honesty:** the figures in (04) are the measured results from `11-performance.md` and `08-failure-drills.md`, with the setup stated under them. The footer states that the downstream services are simulated.
* **Layout by width:** from 1280 px the copy holds still on the left and the scene plays out on the right. The camera's sideways offset and distance are computed from the screen's aspect ratio, so the line of five services (Flow, Failure, Events) and the closing stack (Measured) always sit fully in the right half, clear of the copy. Below 1280 px the copy sits at the top and the scene below it, centred; the camera pulls back until all five services fit across the screen, however narrow, and the fog moves back with it. On phones the service labels are hidden and the scene sits a little lower. Each chapter's copy fades in only once it has settled at the top, so it never slides across the scene while scrolling.
* **Cost:** the page and its scene load on demand (about 22 kB gzip together, plus three.js, which the topology already uses). It calls no API. Without WebGL the story still reads; with reduced motion the scene follows the scroll without easing or idle movement.

## Visual guardrails

Do: generous whitespace, one accent per view, hairline borders, tabular numerals, honest empty states.
Don't: glowing outlines, neon, stacked metric cards, purple gradients, oversized icons, gamey 3D (no starfields, no grids to the horizon, no lens flares).
