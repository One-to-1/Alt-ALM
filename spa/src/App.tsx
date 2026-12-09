import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { GridColumn, Project, TreeNode, TreeRow, LinkTarget } from './api/client.ts'
import { ApiError, fetchProjects, fetchTreePath } from './api/client.ts'
import { DataGrid } from './grid/DataGrid.tsx'
import { ColumnPicker } from './grid/ColumnPicker.tsx'
import { AlmFavorites } from './grid/AlmFavorites.tsx'
import { FilterPanel } from './grid/FilterPanel.tsx'
import type { GridView as SavedView } from './grid/viewState.ts'
import { readView, writeView } from './grid/viewState.ts'
import { GroupBar } from './grid/GroupBar.tsx'
import { TreeGrid } from './tree/TreeGrid.tsx'
import { ExportCsv } from './grid/ExportCsv.tsx'
import { DetailPane } from './detail/DetailPane.tsx'
import { RecordCreator } from './detail/RecordCreator.tsx'
import { Splitter } from './shell/Splitter.tsx'
import { ModuleRail } from './shell/ModuleRail.tsx'
import { PaneToggle } from './shell/PaneToggle.tsx'
import { MAIN_MIN, useSidePane } from './shell/useSidePane.ts'
import type { SidePane } from './shell/useSidePane.ts'
import { ShortcutSheet } from './shell/ShortcutSheet.tsx'
import { GeneratorPanel } from './generator/GeneratorPanel.tsx'
import { HomePanel } from './home/HomePanel.tsx'
import { AnalysisPanel } from './analysis/AnalysisPanel.tsx'
import { DashboardPanel } from './analysis/DashboardPanel.tsx'
import { BusinessModelsPanel } from './bpm/BusinessModelsPanel.tsx'
import { LibrariesPanel } from './libraries/LibrariesPanel.tsx'
import { UnattachedNote } from './tree/UnattachedNote.tsx'
import { isUnattached, unattachedRow } from './tree/unattached.ts'
import {
  ChevronLeft,
  Close,
  GlassPanes,
  GridView,
  KeyboardIcon,
  MenuIcon,
  Moon,
  Monitor,
  PanelRight,
  Search,
  SolidPane,
  Sun,
  TreeView,
} from './shell/icons.tsx'
import {
  applySurface,
  applyTheme,
  glassUnavailable,
  readSurface,
  readTheme,
  SURFACES,
  THEMES,
  type Surface,
  type Theme,
} from './shell/theme.ts'
import {
  clearKey,
  defaultColumns,
  readNumber,
  readString,
  readStringList,
  writeNumber,
  writeString,
  writeStringList,
} from './shell/prefs.ts'
import { readUrlState, writeUrlState } from './shell/urlState.ts'
import type { UrlState } from './shell/urlState.ts'
import { entryDepth, isPanelEntry, planPop, pushEntry, unmarkPanel } from './shell/browserHistory.ts'
import './App.css'

/**
 * Every collection the app can be pointed at, including ones that are not modules.
 *
 * `test-instances` and `runs` are in here so a link can open one — a test set's related records
 * reach its instances, and an instance's reach its runs — but they are deliberately NOT on
 * {@link MODULES}.
 */
const COLLECTIONS = [
  'requirements',
  'tests',
  'test-sets',
  'test-instances',
  'runs',
  'defects',
  'releases',
  'resources',
] as const
type Collection = (typeof COLLECTIONS)[number]

/**
 * The collections this build renders a screen for — half of what makes a rail entry navigable; the
 * server supplies the other half (whether the API can reach it at all).
 *
 * ⚠️ **Test instances are absent and runs are present**, which looks inconsistent and is not. The
 * reference is ALM's own left rail: it lists **Test Runs** under Testing as a module in its own
 * right, and it does not list test instances at all — an instance lives inside a test set, reachable
 * by drilling into one. So runs get a rail entry and instances stay a link target only.
 *
 * An earlier version excluded runs too. That was right for the header bar it was written for, where
 * the four entries read as peers; it is wrong against ALM's actual rail, which is now what this
 * mirrors.
 */
const MODULES = [
  'requirements',
  'tests',
  'test-sets',
  'runs',
  'defects',
  'releases',
  'resources',
] as const satisfies readonly Collection[]

/**
 * Alt-ALM's own panels: rail entries that open a tool, not an ALM collection (P4a S8 — the record
 * generator). ⚠️ Never in {@link COLLECTIONS}: those are interpolated into `/api/grid/{c}`, and the
 * BFF's matching rule (`ModuleService.PANELS`) keeps them off its collection allowlist too.
 */
const PANELS = ['generator', 'analysis-view', 'dashboard-view', 'business-models', 'homepage', 'libraries'] as const
type Panel = (typeof PANELS)[number]

/** The slot class of a side pane: docked (pinned, full width) or a sliver that may be expanded over the main pane. */
function sideClass(side: 'left' | 'right', pane: SidePane): string {
  if (pane.docked) return `app-side app-side-${side} is-docked`
  return `app-side app-side-${side} is-sliver${pane.expanded ? ' is-expanded' : ''}`
}

/** A panel's name in the sub bar - the rail's own labels (ModuleService). */
const PANEL_LABELS: Record<Panel, string> = {
  generator: 'Record Generator',
  'analysis-view': 'Analysis View',
  'dashboard-view': 'Dashboard View',
  'business-models': 'Business Models',
  homepage: 'My Homepage',
  libraries: 'Libraries',
}

function isPanel(value: string | null): value is Panel {
  return value !== null && (PANELS as readonly string[]).includes(value)
}

/** What the rail can open: every module, and the panels. */
const RAIL_TARGETS: readonly string[] = [...MODULES, ...PANELS]

/**
 * ALM's own module names, not the collection names.
 *
 * The distinction matters to anyone who has used the stock client: the module is **Test Plan** and
 * the records in it are *tests*; the module is **Test Lab** and the records in it are *test sets*.
 * Labelling the modules "Tests" and "Test Sets" named the rows instead of the place, which is not
 * how the product or its documentation talks — and this app exists to be recognisable to people who
 * know ALM.
 *
 * Test instances and runs sit *inside* Test Lab in the stock client rather than beside it. They are
 * top-level here because Alt-ALM has no in-module navigation yet; when Test Lab gains a test-set →
 * instances → runs drill-down, these two fold into it.
 */
const COLLECTION_LABELS: Record<Collection, string> = {
  requirements: 'Requirements',
  tests: 'Test Plan',
  'test-sets': 'Test Lab',
  'test-instances': 'Test Instances',
  runs: 'Runs',
  defects: 'Defects',
  releases: 'Releases',
  resources: 'Test Resources',
}

/** Which tree collection navigates each module. Absent = that module has no tree. */
const TREE_FOR: Partial<Record<Collection, string>> = {
  requirements: 'requirements',
  tests: 'test-folders',
  'test-sets': 'test-set-folders',
  // P3: the release tree's root is discovered like every other (probe 15 found id 1 "Releases"), never assumed.
  releases: 'release-folders',
  // Probe 64: one root ("Resources", parent-id 0), found the same way as every other tree.
  resources: 'resource-folders',
}

/**
 * Modules shown but not written by Alt-ALM, even on a writable project - the BFF's AlmCollections.READ_ONLY_MODULES,
 * which also reports `writable: false` for their grids. Here it only hides New, which is decided before any grid loads.
 * Empty since Test Resources became writable (the BFF fills what a resource create needs, probe 64).
 */
const READ_ONLY_MODULES: ReadonlySet<string> = new Set<string>([])

/**
 * Modules whose records cannot be CREATED here, with the way they do come into being - shown instead of New (critique
 * 2026-12-04: New on Test Runs led to a guaranteed refusal). Runs stay editable; only POST runs is refused (ALM makes a
 * run when a test instance is executed).
 */
const NOT_CREATABLE: Readonly<Partial<Record<Collection, string>>> = {
  runs: 'Runs are created by executing a test instance in Test Lab.',
}

const DENSITIES = ['comfortable', 'compact', 'condensed'] as const
type Density = (typeof DENSITIES)[number]

const VIEWS = ['tree', 'grid'] as const
type View = (typeof VIEWS)[number]

const DETAIL_MIN = 280
const DETAIL_MAX = 900
/** The module rail's width (ModuleRail.css). */
const RAIL_WIDTH = 204
/** An unpinned side pane's sliver - icons only (App.css --side-sliver). */
const SLIVER = 44
/** The glass gutters around and between the three panes (index.css --pane-gap x 4). */
const GUTTERS = 32

/**
 * The main grid narrowed to the records belonging to one other record.
 *
 * ALM's Test Lab is the case this exists for: you pick a test set and the grid becomes *that set's*
 * instances, not all of them. It generalises past Test Lab because the filter is not written down
 * anywhere in this file — it arrives on the related table (see `isScopable`), so any related tab
 * that names a scope column can be opened the same way.
 */
interface RecordScope {
  collection: Collection
  /** The column on `collection` holding `parentId`. */
  field: string
  parentId: string
  /** Clauses that do not depend on the parent record, e.g. a polymorphic discriminator. */
  fixed: Record<string, string>
  /** What the parent record is called, for the breadcrumb. */
  parentLabel: string
  /** Where the drill-in came from, so leaving goes back rather than to some default. */
  fromCollection: Collection
  fromId: string
}

/** Everything a Back step restores. */
interface NavPoint {
  view: View
  collection: Collection
  folder: TreeNode | null
  rowId: string | null
  /** The id picked in a folder tree, whose record lives in the TREE's collection (see detailCollection). */
  treeRowId: string | null
  search: string
  /** Group drill-in. Restored too, or Back out of a bucket leaves its filter silently applied. */
  groupFields: string[]
  groupValues: string[]
  /** Restored for the same reason: Back out of a scope must not leave its filter applied. */
  scope: RecordScope | null
}

function projectKey(project: Project): string {
  return `${project.domain}/${project.project}`
}

/** Narrows a URL-supplied module name to one this build actually has. */
function isCollection(value: string | null): value is Collection {
  return value !== null && (COLLECTIONS as readonly string[]).includes(value)
}

type ProjectsStatus = 'loading' | 'ready' | 'error' | 'empty'

function App() {
  // Read once, at startup. Later reads would fight the effect that writes it.
  const initialUrl = useRef(readUrlState()).current

  const [projects, setProjects] = useState<Project[]>([])
  const [projectsStatus, setProjectsStatus] = useState<ProjectsStatus>('loading')
  const [projectsError, setProjectsError] = useState<ApiError | null>(null)
  const [selectedProjectKey, setSelectedProjectKey] = useState<string | null>(null)
  const [collection, setCollection] = useState<Collection>(() =>
    isCollection(initialUrl.collection) ? initialUrl.collection : 'requirements',
  )
  /**
   * An open panel, which takes the place of the grid and detail panes. Kept apart from `collection`
   * on purpose: the collection effects below (clear on switch, restore a parked scope) are ordered
   * with care, and a panel is not a collection they should ever see. The collection underneath is
   * left as it was, so closing the panel returns to it.
   */
  const [panel, setPanel] = useState<Panel | null>(() =>
    isPanel(initialUrl.collection) ? initialUrl.collection : null,
  )

  const [density, setDensity] = useState<Density>(() =>
    readString<Density>('density', 'compact', DENSITIES),
  )
  // The address wins over the stored preference: a link that says grid must open a grid, even for
  // someone whose last session ended in tree view.
  const [view, setView] = useState<View>(
    () => initialUrl.view ?? readString<View>('view', 'tree', VIEWS),
  )
  const [theme, setTheme] = useState<Theme>(readTheme)
  const [detailWidth, setDetailWidth] = useState(() =>
    readNumber('detailWidth', 460, DETAIL_MIN, DETAIL_MAX),
  )

  useEffect(() => applyTheme(theme), [theme])
  const [surface, setSurface] = useState<Surface>(readSurface)
  useEffect(() => applySurface(surface), [surface])
  // Read once: the OS setting rarely changes mid-session, and CSS enforces it live regardless.
  const [noGlass] = useState(glassUnavailable)

  const [folder, setFolder] = useState<TreeNode | null>(null)
  const [selectedRowId, setSelectedRowId] = useState<string | null>(initialUrl.id)
  /**
   * Bumped when a record is deleted, to force the list to re-read.
   *
   * ⚠️ Also bumped for an UNKNOWN delete outcome, where the row may still be there. Both cases have
   * the same requirement of the list: stop showing what it currently shows, because it is no longer
   * evidence either way.
   */
  const [listReloadToken, setListReloadToken] = useState(0)
  /** True while the New Record form occupies the detail pane. */
  const [creating, setCreating] = useState(false)
  /** A record to expand the tree down to. Set by a link, cleared once the tree has consumed it. */
  const [revealId, setRevealId] = useState<string | null>(null)
  const [revealIds, setRevealIds] = useState<string[]>([])
  /** A cross-module link, parked until the module switch has cleared the old selection. */
  const pendingReveal = useRef<{ collection: Collection; id: string } | null>(null)
  const [searchDraft, setSearchDraft] = useState(initialUrl.search ?? '')
  const [search, setSearch] = useState(initialUrl.search ?? '')
  const [columns, setColumns] = useState<string[] | null>(null)
  /** Group-by: the fields (outermost first, #157), and the groups drilled into per level. Grid view only. */
  const [groupFields, setGroupFields] = useState<string[]>([])
  const [groupValues, setGroupValues] = useState<string[]>([])
  /** Columns of the current grid, lifted so the group control can offer the groupable ones. */
  const [availableColumns, setAvailableColumns] = useState<GridColumn[]>([])
  /** The grid narrowed to one record's related rows — Test Lab's drill-down. */
  const [scope, setScope] = useState<RecordScope | null>(null)
  /** Parked across the module switch, exactly like {@link pendingReveal} and for the same reason. */
  const pendingScope = useRef<RecordScope | null>(null)

  // Back history. A ref, not state, because pushing must never itself trigger a render — the push
  // happens inside the same handler that changes what it is recording.
  const historyRef = useRef<NavPoint[]>([])
  /**
   * The row picked in the tree, when that is what is selected. In a folder tree (Test Plan, Test Lab, Releases, Test
   * Resources) the rows are FOLDERS: their ids belong to the tree's collection, and showing one from the module's
   * collection answered "not found" - or, where ids collide, someone else's record.
   */
  const [treeRowId, setTreeRowId] = useState<string | null>(null)
  const [canGoBack, setCanGoBack] = useState(false)
  /**
   * The browser entry the app's stack starts from (shell/browserHistory.ts): each step on the stack is one browser
   * entry above it. Re-read after a reload or a project switch, when the stack starts again.
   */
  const historyBase = useRef(entryDepth(window.history.state))
  /** Where the app is now, as a Back point - read by the popstate handler, which outlives any one render. */
  const here = useRef<NavPoint | null>(null)
  const collectionNow = useRef(collection)
  useEffect(() => {
    here.current = { view, collection, folder, rowId: selectedRowId, treeRowId, search, groupFields, groupValues, scope }
    collectionNow.current = collection
  }, [view, collection, folder, selectedRowId, treeRowId, search, groupFields, groupValues, scope])

  /** Puts a point on the app's stack without a browser entry (Forward pads with these). */
  const stackPoint = useCallback((point: NavPoint) => {
    historyRef.current.push(point)
    // 50 steps is far more than anyone walks back through, and bounds the memory. The browser entry under the
    // dropped point now predates the stack, so the base moves up with it.
    if (historyRef.current.length > 50) {
      historyRef.current.shift()
      historyBase.current += 1
    }
    setCanGoBack(true)
  }, [])

  const pushHistory = useCallback(() => {
    if (here.current) stackPoint(here.current)
    pushEntry(historyBase.current + historyRef.current.length)
  }, [stackPoint])

  /** Puts the app back at a point taken off its stack. */
  const restore = useCallback((previous: NavPoint) => {
    setPanel(null)
    setView(previous.view)
    // A module switch clears the selection in its effect, so the row is parked for that effect to re-apply - set
    // directly, Back into another module landed on its list with nothing selected.
    if (previous.collection !== collectionNow.current && previous.rowId) {
      pendingReveal.current = { collection: previous.collection, id: previous.rowId }
    }
    setCollection(previous.collection)
    setFolder(previous.folder)
    setSelectedRowId(previous.rowId)
    setTreeRowId(previous.treeRowId)
    setSearch(previous.search)
    setSearchDraft(previous.search)
    setGroupFields(previous.groupFields)
    setGroupValues(previous.groupValues)
    // Parked rather than set: the collection change above will clear it on the next tick, and the
    // pending effect is the one place that survives that.
    pendingScope.current = previous.scope
    setScope(previous.scope)
    setCanGoBack(historyRef.current.length > 0)
  }, [])

  /** Closes a panel: by popping its browser entry when it has one, so Forward can reopen it. */
  const closePanel = useCallback(() => {
    if (isPanelEntry(window.history.state)) window.history.back()
    else setPanel(null)
  }, [])

  /** The in-app Back: the browser's, so the two never disagree; the popstate handler below does the work. */
  const goBack = useCallback(() => {
    if (historyRef.current.length > 0) window.history.back()
  }, [])

  useEffect(() => {
    let cancelled = false
    fetchProjects()
      .then((result) => {
        if (cancelled) return
        setProjects(result)
        setProjectsStatus(result.length === 0 ? 'empty' : 'ready')
        if (result.length > 0) {
          // Honour the address, but only for a project the server says is readable — a stale or
          // hand-edited link must not put the app in a state every request 403s from.
          const requested = result.find((p) => projectKey(p) === initialUrl.project)
          setSelectedProjectKey(projectKey(requested ?? result[0]))
        }
      })
      .catch((err: unknown) => {
        if (cancelled) return
        setProjectsError(
          err instanceof ApiError
            ? err
            : new ApiError({
                kind: 'unknown',
                message: 'Could not load the project list.',
                retryable: false,
                status: null,
              }),
        )
        setProjectsStatus('error')
      })
    return () => {
      cancelled = true
    }
    // Read once at startup and never reassigned, so this list is stable; it is spelled out to keep
    // the exhaustive-deps rule honest rather than silenced.
  }, [initialUrl.project])

  useEffect(() => writeString('density', density), [density])
  useEffect(() => writeString('view', view), [view])
  useEffect(() => writeNumber('detailWidth', detailWidth), [detailWidth])

  // The menu and the preview slide over the main pane, or dock beside it when pinned and there is room
  // (user, 2026-12-04). "Room" is the window's width in CSS px, so browser zoom is accounted for by itself.
  const [viewportWidth, setViewportWidth] = useState(() => window.innerWidth)
  useEffect(() => {
    const onResize = () => setViewportWidth(window.innerWidth)
    window.addEventListener('resize', onResize)
    return () => window.removeEventListener('resize', onResize)
  }, [])
  const menu = useSidePane('menuPinned', viewportWidth - GUTTERS - RAIL_WIDTH - SLIVER >= MAIN_MIN)
  const preview = useSidePane(
    // A new key, not 'previewPinned': the preview now DOCKS by default whenever it fits (critique 2026-12-04, user
    // chose it), and every browser that ran #74/#75 has 'no' stored under the old key.
    'previewDocked',
    viewportWidth - GUTTERS - (menu.docked ? RAIL_WIDTH : SLIVER) - detailWidth >= MAIN_MIN,
    panel === null,
    // Clicking another record switches the preview; it must not dismiss it.
    '.app-pane-main tbody tr',
    true,
  )

  // Floating over the main pane, the preview starts BELOW the grid's toolbar: Filter, Columns, Favorites and Export
  // stay reachable while a record is open (critique 2026-12-04 - text-occlusion on all of them).
  // A callback ref (state, not useRef): the slot mounts only after the app has booted, and the effect must run then.
  const [previewSlot, setPreviewSlot] = useState<HTMLDivElement | null>(null)
  const [previewTop, setPreviewTop] = useState(0)
  useEffect(() => {
    const slot = previewSlot
    const main = slot?.parentElement?.querySelector<HTMLElement>('.app-pane-main')
    if (!slot || !main) return
    const measure = () => {
      const bars = main.querySelectorAll<HTMLElement>('.groupbar, .grid-toolbar')
      const last = bars[bars.length - 1]
      setPreviewTop(last ? Math.max(0, Math.round(last.getBoundingClientRect().bottom - slot.getBoundingClientRect().top)) : 0)
    }
    // The toolbar may not exist yet (the grid is still loading), and it can wrap taller: re-measure on any change to
    // the pane's content or size. Directly, not via requestAnimationFrame - a browser pauses rAF in a window it is not
    // painting, which left the offset at 0. One getBoundingClientRect per batch is cheap, and setState with an
    // unchanged value does not re-render.
    const schedule = () => measure()
    measure()
    const resize = new ResizeObserver(schedule)
    resize.observe(main)
    const mutation = new MutationObserver(schedule)
    mutation.observe(main, { childList: true, subtree: true })
    window.addEventListener('resize', schedule)
    return () => {
      resize.disconnect()
      mutation.disconnect()
      window.removeEventListener('resize', schedule)
    }
  }, [previewSlot, panel, collection, view, preview.docked, preview.expanded])
  const { show: showPreview, hide: hidePreview } = preview
  // Picking a record (or starting a new one) is asking to see it: the preview comes in. Clearing the
  // selection sends it away, since all it would show is "No record selected".
  useEffect(() => {
    if (selectedRowId !== null || creating) showPreview()
    else hidePreview()
  }, [selectedRowId, creating, showPreview, hidePreview])

  // The keyboard model (critique 2026-12-04). F6 walks the panes - menu, records, preview - the way Windows apps do;
  // "/" goes to the name filter; "?" lists all of it. The row keys themselves live in grid/rowKeys.ts.
  const [shortcutsOpen, setShortcutsOpen] = useState(false)
  const closeShortcuts = useCallback(() => setShortcutsOpen(false), [])
  const { paneRef: menuPaneRef } = menu
  const { paneRef: previewPaneRef } = preview
  useEffect(() => {
    if (shortcutsOpen) return
    const onKey = (e: KeyboardEvent) => {
      if (e.defaultPrevented || e.ctrlKey || e.metaKey || e.altKey) return
      if (e.key === 'F6') {
        e.preventDefault()
        const main = mainPane()
        const regions = [menuPaneRef.current, main, previewPaneRef.current].filter(
          (el): el is HTMLElement => el !== null,
        )
        const here = regions.findIndex((el) => el.contains(document.activeElement))
        // From outside every pane (the header), F6 lands on the records.
        const next =
          here < 0
            ? Math.max(0, main ? regions.indexOf(main) : 0)
            : (here + (e.shiftKey ? -1 : 1) + regions.length) % regions.length
        focusInto(regions[next] ?? null)
        return
      }
      if (isTyping(e.target)) return
      if (e.key === '/') {
        const search = document.getElementById('grid-search')
        if (search) {
          e.preventDefault()
          search.focus()
        }
      } else if (e.key === '?') {
        e.preventDefault()
        setShortcutsOpen(true)
      }
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [shortcutsOpen, menuPaneRef, previewPaneRef])

  // A project switch invalidates everything, history included: those nodes and rows do not exist
  // in the new project, so a Back into them would 404.
  //
  // Clears only on an ACTUAL change from one project to another, compared against the previous
  // value rather than counting runs.
  //
  // ⚠️ A "skip the first run" flag does not work here, and fails in a way that only shows up in dev:
  // StrictMode double-invokes effects, so the second invocation finds the flag already set and
  // clears the very selection the address asked for. Arriving at a link would drop you on an empty
  // pane in `npm run dev` and work in the built app — a difference nobody wants to debug twice.
  const previousProject = useRef<string | null>(null)
  useEffect(() => {
    const previous = previousProject.current
    previousProject.current = selectedProjectKey
    // null -> first project is the initial load, not a switch.
    if (previous === null || previous === selectedProjectKey) return

    setFolder(null)
    setSelectedRowId(null)
    setSearch('')
    setSearchDraft('')
    setColumns(null)
    setGroupFields([])
    setGroupValues([])
    historyRef.current = []
    historyBase.current = entryDepth(window.history.state)
    setCanGoBack(false)
  }, [selectedProjectKey])

  /**
   * Applies an address the browser moved to - a step the app's stack cannot restore (shell/browserHistory.ts). The
   * address holds the project, module, view, record and search only, so a folder scope or group drill-in is dropped
   * when the address differs; when it matches where the app is (Back out of a panel), nothing else is touched.
   */
  const applyAddress = useRef<(url: UrlState) => void>(() => {})
  useEffect(() => {
    applyAddress.current = (url) => {
      if (url.project && url.project !== selectedProjectKey && projects.some((p) => projectKey(p) === url.project)) {
        setSelectedProjectKey(url.project)
      }
      if (isPanel(url.collection)) {
        setPanel(url.collection)
        return
      }
      setPanel(null)
      const target = isCollection(url.collection) ? url.collection : collection
      const same =
        url.project === selectedProjectKey &&
        target === collection &&
        (url.view ?? view) === view &&
        url.id === selectedRowId &&
        (url.search ?? '') === search
      if (same) return
      setFolder(null)
      setGroupFields([])
      setGroupValues([])
      setScope(null)
      if (url.view) setView(url.view)
      setSearch(url.search ?? '')
      setSearchDraft(url.search ?? '')
      setTreeRowId(null)
      if (target !== collection) {
        pendingReveal.current = url.id ? { collection: target, id: url.id } : null
        setCollection(target)
      } else {
        setSelectedRowId(url.id)
      }
    }
  })

  // The browser's Back and Forward (shell/browserHistory.ts has the rules).
  useEffect(() => {
    const onPop = (event: PopStateEvent) => {
      const plan = planPop(entryDepth(event.state), historyBase.current, historyRef.current.length)
      if (plan.kind === 'pop') {
        let point: NavPoint | undefined
        for (let i = 0; i < plan.steps; i++) point = historyRef.current.pop() ?? point
        if (point) restore(point)
        return
      }
      if (plan.reset) {
        historyRef.current = []
        historyBase.current = entryDepth(event.state)
        setCanGoBack(false)
      }
      for (let i = 0; i < plan.pad; i++) if (here.current) stackPoint(here.current)
      applyAddress.current(readUrlState())
    }
    window.addEventListener('popstate', onPop)
    return () => window.removeEventListener('popstate', onPop)
  }, [restore, stackPoint])

  // A cross-module link's selection is applied by the module-switch effect below, AFTER it clears - see there.

  // Ask the server which ancestors the tree must open to show the record. One round trip, because
  // ALM has no "ancestors of" query and the walk is one read per level.
  useEffect(() => {
    if (!revealId || !selectedProjectKey) return
    const treeCollection = TREE_FOR[collection]
    if (!treeCollection) {
      // A module with no tree (Defects, Runs) reveals by selection alone, which is all there is.
      setRevealId(null)
      return
    }
    let cancelled = false
    // In a folder tree the record is not a folder: ask for its folder's chain (Test Lab's test sets). A tree that
    // files no such leaves answers 400, which lands in the catch below - selection without expansion, as before.
    fetchTreePath(selectedProjectKey, treeCollection, revealId, treeCollection === collection ? undefined : collection)
      .then((path) => {
        if (cancelled) return
        // Every ancestor except the record itself needs opening; opening the record too would
        // expand a leaf's (empty) children for no reason.
        setRevealIds(path.ids.slice(0, -1))
      })
      .catch(() => {
        // The record may not be in this tree at all — a test-set instance, say. Selection still
        // works; only the expansion is lost, so this is not worth an error state.
        if (!cancelled) setRevealIds([])
      })
      .finally(() => {
        if (!cancelled) setRevealId(null)
      })
    return () => {
      cancelled = true
    }
  }, [revealId, selectedProjectKey, collection])

  // Keep the address in step with where the app is, so a reload returns here and the URL can be
  // sent to someone else. Preferences stay out of it: a link should not restyle the recipient.
  useEffect(() => {
    if (projectsStatus !== 'ready') return
    writeUrlState(
      panel
        ? { project: selectedProjectKey, collection: panel, view: null, id: null, search: null }
        : {
            project: selectedProjectKey,
            collection,
            view,
            id: selectedRowId,
            search: search === '' ? null : search,
          },
    )
  }, [projectsStatus, selectedProjectKey, collection, view, selectedRowId, search, panel])

  // A module switch keeps history (Back to the previous module is useful) but drops the scope,
  // since a requirements folder means nothing in Defects.
  //
  // Same previous-value comparison as the project effect, and for the same StrictMode reason: the
  // module named in the address is not a switch away from anything.
  const previousCollection = useRef(collection)
  useEffect(() => {
    const previous = previousCollection.current
    previousCollection.current = collection
    if (previous === collection) return

    setFolder(null)
    setSelectedRowId(null)
    setSearch('')
    setSearchDraft('')
    setColumns(null)
    setGroupFields([])
    setGroupValues([])

    // ⚠️ The scope is restored here rather than in an effect of its own, and the ordering is the
    // whole reason. A separate effect declared above this one applied the parked scope and then
    // this one — running second, as effects do, in declaration order — set it straight back to
    // null. The grid filtered correctly and the breadcrumb never appeared, so the drill-in looked
    // like it worked and had quietly lost the only thing saying what it was showing.
    setScope(
      pendingScope.current?.collection === collection ? pendingScope.current : null,
    )
    pendingScope.current = null

    // ⚠️ Same trap, same fix, for a cross-module link (2026-12-04): applied in an effect of its own, declared above
    // this one, the link's selection was set and then cleared by the `setSelectedRowId(null)` above. Every link into
    // another module - an instance from a test set's Execution Grid, from a folder's instances - landed on the right
    // list with nothing selected.
    const pending = pendingReveal.current
    if (pending && pending.collection === collection) {
      pendingReveal.current = null
      setSelectedRowId(pending.id)
      setRevealId(pending.id)
    }
  }, [collection])

  const activeProject = useMemo(
    () => projects.find((p) => projectKey(p) === selectedProjectKey) ?? null,
    [projects, selectedProjectKey],
  )

  const treeCollection = TREE_FOR[collection]
  const columnsKey = `columns.${selectedProjectKey ?? ''}.${collection}`

  /**
   * The grid's field filters and sort, saved per project and module (#154–156, #158).
   *
   * Re-read DURING render when the project or module changes (React's derived-state pattern), not in
   * an effect: an effect would let the grid fetch once with the previous module's filters — a 400 for
   * any field the new entity lacks — before the right ones arrived.
   */
  const viewKey = `${selectedProjectKey ?? ''}|${collection}`
  const [gridView, setGridView] = useState<SavedView>(() => readView(selectedProjectKey, collection))
  const [gridViewFor, setGridViewFor] = useState(viewKey)
  if (gridViewFor !== viewKey) {
    setGridViewFor(viewKey)
    setGridView(readView(selectedProjectKey, collection))
  }
  const changeGridView = useCallback(
    (next: SavedView) => {
      setGridView(next)
      writeView(selectedProjectKey, collection, next)
    },
    [selectedProjectKey, collection],
  )

  // A draft belongs to the collection and project it was typed against. Carrying it across would
  // post one entity's fields to another, which the BFF validator would refuse — after the user had
  // filled in a form for nothing.
  useEffect(() => {
    setCreating(false)
  }, [collection, selectedProjectKey])

  const filters = useMemo(() => {
    // The saved field filters first, so everything below — folder, search, group, drill-in scope —
    // narrows on top of them and a saved filter can never widen a scope.
    const f: Record<string, string> = { ...gridView.filters }
    if (folder) f['parent-id'] = folder.id
    if (search.trim() !== '') f['name'] = search.trim()
    // Drilling into a group re-queries rather than filtering the loaded page: the grid holds one
    // page, so filtering locally would show only the part of a 117-row bucket that happened to be
    // loaded, beside a count that says 117.
    groupValues.forEach((value, level) => {
      // `drill` values: the group's own value, or "" for an empty group (probe 47)
      if (groupFields[level]) f[groupFields[level]] = value
    })
    // A drill-in scope is not a folder and not a search: it is the defining clause of what this
    // grid IS. Applied last so nothing above can quietly widen it.
    if (scope) {
      Object.assign(f, scope.fixed)
      f[scope.field] = scope.parentId
    }
    return f
  }, [gridView.filters, folder, search, groupFields, groupValues, scope])

  const resolveColumns = useCallback(
    (available: GridColumn[]) => {
      setAvailableColumns(available)
      if (columns !== null) return
      const stored = readStringList(columnsKey)
      const names = new Set(available.map((c) => c.name))
      // Drop stored names the project no longer has, rather than rendering empty columns.
      const valid = stored?.filter((n) => names.has(n)) ?? null
      setColumns(valid && valid.length > 0 ? valid : defaultColumns(available))
    },
    [columns, columnsKey],
  )

  const changeColumns = useCallback(
    (next: string[]) => {
      setColumns(next)
      writeStringList(columnsKey, next)
    },
    [columnsKey],
  )

  const resetColumns = useCallback(
    (available: GridColumn[]) => {
      clearKey(columnsKey)
      setColumns(defaultColumns(available))
    },
    [columnsKey],
  )

  /**
   * Tree click: show the record, never navigate away from the tree. A LEAF (a test set in Test Lab's folder tree) is a
   * record of the module's own collection, so it is selected like a grid row - not as a tree row, whose id would be
   * looked up in the folder collection.
   */
  const handleTreeSelect = useCallback(
    (row: TreeRow, via?: 'keys') => {
      // Arrow browsing is not a step: Back returns to before the browse, not one row up.
      if (via !== 'keys') pushHistory()
      setSelectedRowId(row.id)
      setTreeRowId(row.collection ? null : row.id)
    },
    [pushHistory],
  )

  /**
   * Tree <-> Grid. A FOLDER picked in the tree is not a record of the grid's collection: carried across, the pane looked
   * up test set 18 for folder 18 and said "not found" (or, where ids collide, showed someone else's record). So a
   * folder selection is dropped; a selection of the module's own records survives the switch.
   */
  const switchView = useCallback(
    (next: View) => {
      if (next === view) return
      pushHistory()
      if (treeRowId !== null && treeRowId === selectedRowId && treeCollection !== collection) setSelectedRowId(null)
      setTreeRowId(null)
      setView(next)
    },
    [view, treeRowId, selectedRowId, treeCollection, collection, pushHistory],
  )

  /** Double-click: scope the flat grid to this node and switch to it. */
  const handleOpenInGrid = useCallback(
    (row: TreeRow) => {
      pushHistory()
      setFolder({
        id: row.id,
        name: row.values['name']?.[0] ?? `#${row.id}`,
        parentId: row.parentId,
        hasChildren: row.hasChildren,
      })
      setSelectedRowId(null)
      setView('grid')
    },
    [pushHistory],
  )

  const handleSelectRow = useCallback(
    (id: string, via?: 'keys') => {
      if (via !== 'keys') pushHistory()
      setSelectedRowId(id)
    },
    [pushHistory],
  )

  const clearScope = useCallback(() => {
    pushHistory()
    setFolder(null)
    setSearch('')
    setSearchDraft('')
  }, [pushHistory])

  /**
   * Open one record's related rows as the main grid — ALM's Test Lab drill-down.
   *
   * Leaving the scope returns to the record it came from rather than to a bare collection: the rows
   * only ever meant anything relative to that record, so dropping the user into all 227 test
   * instances would be a different screen, not a wider one.
   */
  const drillIn = useCallback(
    (next: RecordScope) => {
      pushHistory()
      // Cleared FIRST, in both branches. The module switch clears it too, but that happens in an
      // effect — one render commits with the new collection and the old record still selected, and
      // the pane spends it asking for detail/test-instances/<a test set's id>. It 404s, which is
      // the polite version; the id could equally have existed in the new collection and quietly
      // shown a different record. Same shape as the tree race in gap 0e.
      setSelectedRowId(null)
      if (next.collection === collection) {
        setScope(next)
        return
      }
      pendingScope.current = next
      setCollection(next.collection)
    },
    [collection, pushHistory],
  )

  const leaveScope = useCallback(() => {
    if (!scope) return
    pushHistory()
    const back = scope
    setScope(null)
    pendingReveal.current = { collection: back.fromCollection, id: back.fromId }
    setCollection(back.fromCollection)
  }, [scope, pushHistory])

  /**
   * Follow a link from a related-records tab to the record it points at.
   *
   * ALM opens the linked record *where it lives* — the right module, revealed in the hierarchy —
   * not just its fields in a pane, and that is the behaviour worth copying: an id you cannot locate
   * is barely more useful than an id you cannot click.
   *
   * The reveal is a two-step because the module switch deliberately clears the selection (a
   * requirements folder means nothing in Defects). Setting the id in the same tick would be wiped by
   * that effect, so it is parked here and applied once the switch has settled.
   */
  const revealRecord = useCallback(
    (target: LinkTarget) => {
      if (!isCollection(target.collection)) return
      pushHistory()
      if (target.collection === collection) {
        setSelectedRowId(target.id)
        setRevealId(target.id)
        return
      }
      pendingReveal.current = { collection: target.collection, id: target.id }
      setCollection(target.collection)
    },
    [collection, pushHistory],
  )

  if (projectsStatus === 'loading') {
    return (
      <div className="app-boot" role="status">
        <strong>Connecting to ALM…</strong>
      </div>
    )
  }

  if (projectsStatus === 'error') {
    return (
      <div className="app-boot app-boot-error" role="alert">
        <strong>Could not reach the Alt-ALM server</strong>
        <span>{projectsError?.message}</span>
        <span className="app-boot-hint">
          If it was just restarted, give it a minute and reload. If it stays down, the Alt-ALM server needs looking
          at by whoever runs it in your office.
        </span>
        <button type="button" className="btn" onClick={() => window.location.reload()}>
          Reload
        </button>
      </div>
    )
  }

  if (projectsStatus === 'empty' || !activeProject || !selectedProjectKey) {
    return (
      <div className="app-boot">
        <strong>No projects are configured</strong>
        <span className="app-boot-hint">
          Set <code>alt-alm.alm.readable-projects</code> to enrol one.
        </span>
      </div>
    )
  }

  // A scope suppresses the tree even in tree view. The hierarchy belongs to the whole collection;
  // showing one record's slice inside it would put rows under folders that do not contain them.
  const showTree = view === 'tree' && treeCollection !== undefined && scope === null

  return (
    <div className="app" data-density={density}>
      <a
        className="skip-link"
        href="#main"
        onClick={(e) => {
          e.preventDefault()
          focusInto(mainPane())
        }}
      >
        Skip to {panel !== null ? PANEL_LABELS[panel] : COLLECTION_LABELS[collection]}
      </a>
      {shortcutsOpen && <ShortcutSheet onClose={closeShortcuts} />}
      <header className="app-bar">
        <div className="app-brand">
          Alt<span className="app-brand-dim">-ALM</span>
        </div>

        <div className="app-bar-right">
          {/* Three states, not two: "system" stamps no attribute and lets the OS decide, so a
              machine that switches at sunset carries the app with it. */}
          <div className="app-themetoggle" role="group" aria-label="Colour theme">
            {THEMES.map((t) => (
              <button
                key={t}
                type="button"
                className={`app-themebtn${theme === t ? ' is-active' : ''}`}
                aria-pressed={theme === t}
                title={t === 'system' ? 'Follow the system theme' : `Always ${t}`}
                onClick={() => setTheme(t)}
              >
                {t === 'light' ? <Sun /> : t === 'dark' ? <Moon /> : <Monitor />}
                <span className="sr-only">
                  {t === 'system' ? 'Follow the system theme' : `Always ${t}`}
                </span>
              </button>
            ))}
          </div>

          {/* Glass or solid panes (P7a). When the OS asks for reduced transparency, or the browser cannot
              blur, CSS keeps everything solid, so the switch is disabled and says why. */}
          <div className="app-themetoggle" role="group" aria-label="Surface style">
            {SURFACES.map((v) => {
              const label = noGlass
                ? 'Solid panes: your system asks for reduced transparency, or this browser cannot blur'
                : v === 'glass'
                  ? 'Frosted glass panes'
                  : 'Solid panes'
              const active = noGlass ? v === 'solid' : surface === v
              return (
                <button
                  key={v}
                  type="button"
                  className={`app-themebtn${active ? ' is-active' : ''}`}
                  aria-pressed={active}
                  disabled={noGlass}
                  title={label}
                  onClick={() => setSurface(v)}
                >
                  {v === 'glass' ? <GlassPanes /> : <SolidPane />}
                  <span className="sr-only">{label}</span>
                </button>
              )
            })}
          </div>

          <label className="app-field">
            <span className="sr-only">Project</span>
            <select
              className="field"
              value={selectedProjectKey}
              onChange={(e) => setSelectedProjectKey(e.target.value)}
            >
              {projects.map((p) => (
                <option key={projectKey(p)} value={projectKey(p)}>
                  {p.project}
                  {p.writable ? '' : ' (read only)'}
                </option>
              ))}
            </select>
          </label>

          {!activeProject.writable && (
            <span
              className="badge badge-ro"
              title="This project is not enrolled for writes in this deployment"
            >
              Read only
            </span>
          )}

          <button
            type="button"
            className="app-themebtn app-keysbtn"
            title="Keyboard shortcuts (?)"
            aria-label="Keyboard shortcuts"
            aria-keyshortcuts="?"
            onClick={() => setShortcutsOpen(true)}
          >
            <KeyboardIcon />
          </button>

          <label className="app-field">
            <span className="sr-only">Row density</span>
            <select
              className="field"
              value={density}
              onChange={(e) => setDensity(e.target.value as Density)}
            >
              {DENSITIES.map((d) => (
                <option key={d} value={d}>
                  {d}
                </option>
              ))}
            </select>
          </label>
        </div>
      </header>

      {/* Second bar: where you are and how you got here, separate from what module you are in. On a panel it
          keeps Back (to the module you came from) and the menu toggle, so the menu is reachable everywhere. */}
      <div className="app-subbar">
        <button
          type="button"
          className="btn btn-quiet"
          onClick={panel !== null ? closePanel : goBack}
          disabled={panel === null && !canGoBack}
          title={
            panel !== null
              ? `Back to ${COLLECTION_LABELS[collection]}`
              : canGoBack
                ? 'Back to the previous view'
                : 'Nothing to go back to'
          }
        >
          <ChevronLeft />
          Back
        </button>

        <PaneToggle pane={menu} name="Menu" icon={<MenuIcon />} />

        {panel !== null && (
          <nav className="app-crumbs" aria-label="Scope">
            <h1 className="app-crumb-module">{PANEL_LABELS[panel]}</h1>
          </nav>
        )}

        {panel === null && (
        <>
        {activeProject.writable && !READ_ONLY_MODULES.has(collection) && NOT_CREATABLE[collection] && (
          <span className="app-subbar-hint">{NOT_CREATABLE[collection]}</span>
        )}
        {activeProject.writable && !READ_ONLY_MODULES.has(collection) && !NOT_CREATABLE[collection] && (
          <button
            type="button"
            className="btn btn-quiet"
            onClick={() => {
              setCreating(true)
              // The form takes the detail pane's place, so a selected record would be hidden behind
              // it and still "selected" when it closed. Clearing says what is on screen.
              setSelectedRowId(null)
            }}
            disabled={creating}
            title={`Create a new ${COLLECTION_LABELS[collection]} record`}
          >
            New
          </button>
        )}

        {treeCollection && (
          <div className="app-viewtoggle" role="group" aria-label="Main view">
            {VIEWS.map((v) => (
              <button
                key={v}
                type="button"
                className={`app-viewbtn${view === v ? ' is-active' : ''}`}
                aria-pressed={view === v}
                onClick={() => switchView(v)}
              >
                {v === 'tree' ? <TreeView /> : <GridView />}
                {v === 'tree' ? 'Tree' : 'Grid'}
              </button>
            ))}
          </div>
        )}

        <nav className="app-crumbs" aria-label="Scope">
          <h1 className="app-crumb-module">{COLLECTION_LABELS[collection]}</h1>
          {folder && (
            <>
              <span className="app-crumb-sep" aria-hidden="true">
                /
              </span>
              <span className="app-crumb" title={folder.name}>
                {folder.name}
              </span>
              <button
                type="button"
                className="app-crumb-clear"
                onClick={clearScope}
                aria-label={`Clear folder scope ${folder.name}`}
                title="Clear folder scope"
              >
                <Close />
              </button>
            </>
          )}
        </nav>

        <div className="app-subtools">
        <GoToId
          key={collection}
          noun={COLLECTION_LABELS[collection]}
          onGo={(id) => revealRecord({ entity: '', collection, id, name: '' })}
        />
        {!showTree && (
          <form
            className="app-search"
            onSubmit={(e) => {
              e.preventDefault()
              pushHistory()
              setSearch(searchDraft)
              setSelectedRowId(null)
            }}
          >
            <span className="app-search-icon" aria-hidden="true">
              <Search />
            </span>
            <label className="sr-only" htmlFor="grid-search">
              Filter by name
            </label>
            <input
              id="grid-search"
              className="field app-search-input"
              type="search"
              placeholder="Filter by name…"
              value={searchDraft}
              onChange={(e) => setSearchDraft(e.target.value)}
            />
            {search !== '' && (
              <button
                type="button"
                className="btn btn-quiet"
                onClick={() => {
                  pushHistory()
                  setSearch('')
                  setSearchDraft('')
                }}
              >
                Clear
              </button>
            )}
          </form>
        )}
        <PaneToggle pane={preview} name="Preview" icon={<PanelRight />} />
        </div>
        </>
        )}
      </div>

      <div className="app-body">
        {/* ALM's own left navigation. It replaced the header module bar rather than joining it:
            ALM has one nav, and two would have to agree about what "current module" means. It slides
            over the main pane unless pinned (useSidePane). */}
        <div className={sideClass('left', menu)}>
        <div
          ref={menu.paneRef}
          className="app-side-panel"
          onPointerEnter={menu.onPointerEnter}
          onPointerLeave={menu.onPointerLeave}
          onFocus={menu.onFocus}
        >
        <ModuleRail
          active={panel ?? collection}
          rendered={RAIL_TARGETS}
          onSelect={(c) => {
            if (!menu.docked) menu.hide()
            // A panel first, before any collection handling: 'generator' must never reach
            // setCollection, and from there /api/grid.
            if (isPanel(c)) {
              // Opening a panel is one browser entry, so the browser's Back closes it rather than leaving the app.
              if (panel === null) pushEntry(historyBase.current + historyRef.current.length, true)
              setPanel(c)
              setCreating(false)
              return
            }
            const wasPanel = panel !== null
            if (wasPanel && c === collection && isPanelEntry(window.history.state)) {
              // Back to the module under the panel: that is the panel's own entry popping.
              window.history.back()
              return
            }
            // Left for another module: the entry now holds that module, not a panel.
            if (wasPanel) unmarkPanel()
            setPanel(null)
            if (!isCollection(c) || c === collection) return
            // Leaving a panel is not a step worth Back: the history holds grid states only.
            if (!wasPanel) pushHistory()
            setCollection(c)
          }}
        />
        </div>
        </div>

        {panel === 'homepage' ? (
          <main id="main" tabIndex={-1} className="app-pane app-pane-main app-pane-panel" aria-label="My Homepage">
            <HomePanel projects={projects} current={selectedProjectKey} />
          </main>
        ) : panel === 'analysis-view' ? (
          <main id="main" tabIndex={-1} className="app-pane app-pane-main app-pane-panel" aria-label="Analysis View">
            {selectedProjectKey && <AnalysisPanel key={selectedProjectKey} project={selectedProjectKey} />}
          </main>
        ) : panel === 'dashboard-view' ? (
          <main id="main" tabIndex={-1} className="app-pane app-pane-main app-pane-panel" aria-label="Dashboard View">
            {selectedProjectKey && <DashboardPanel key={selectedProjectKey} project={selectedProjectKey} />}
          </main>
        ) : panel === 'business-models' ? (
          <main id="main" tabIndex={-1} className="app-pane app-pane-main app-pane-panel" aria-label="Business Models">
            {selectedProjectKey && <BusinessModelsPanel key={selectedProjectKey} project={selectedProjectKey} />}
          </main>
        ) : panel === 'libraries' ? (
          <main id="main" tabIndex={-1} className="app-pane app-pane-main app-pane-panel" aria-label="Libraries">
            {selectedProjectKey && <LibrariesPanel key={selectedProjectKey} project={selectedProjectKey} />}
          </main>
        ) : panel === 'generator' ? (
          <main id="main" tabIndex={-1} className="app-pane app-pane-main app-pane-panel" aria-label="Record Generator">
            {/* Keyed by project: a plan, preview or run belongs to the project it was made for. */}
            <GeneratorPanel key={selectedProjectKey} project={activeProject} />
          </main>
        ) : (
        <>

        <main
          id="main"
          tabIndex={-1}
          className="app-pane app-pane-main"
          aria-label={showTree ? 'Folders' : COLLECTION_LABELS[collection]}
          // Enter on the record already selected goes INTO it: focus moves to the preview (Esc comes back). Capture, so
          // the row's own Enter (select) does not run again and add a Back step for a selection that did not change.
          onKeyDownCapture={(e) => {
            if (e.key !== 'Enter' || e.shiftKey || e.ctrlKey || e.metaKey || e.altKey) return
            const row = e.target as HTMLElement
            if (row.tagName !== 'TR' || row.getAttribute('aria-selected') !== 'true') return
            const pane = previewPaneRef.current
            if (!pane) return
            e.preventDefault()
            e.stopPropagation()
            focusInto(pane)
          }}
        >
          {/* Group-by is grid-only. In a tree the rows already have a structure — ALM's own Group By
              applies to the flat grid too, and stacking a second grouping on a hierarchy would
              mean one of the two orderings quietly winning. */}
          {!showTree && (
            <GroupBar
              project={selectedProjectKey}
              collection={collection}
              columns={availableColumns}
              fields={groupFields}
              onFields={setGroupFields}
              values={groupValues}
              onValues={(v) => {
                pushHistory()
                setGroupValues(v)
                setSelectedRowId(null)
              }}
            />
          )}

          {showTree && treeCollection ? (
            <TreeGrid
              project={selectedProjectKey}
              collection={treeCollection}
              reloadToken={listReloadToken}
              selectedId={selectedRowId}
              // A folder row (or a row of a tree that IS its module, like Requirements) vs a leaf of the module.
              selectedCollection={
                (treeRowId !== null && treeRowId === selectedRowId) || treeCollection === collection ? null : collection
              }
              onSelect={handleTreeSelect}
              onOpenInGrid={handleOpenInGrid}
              onColumnsLoaded={resolveColumns}
              visibleColumns={columns ?? undefined}
              revealIds={revealIds}
              renderToolbar={(available) => (
                <>
                  <span className="grid-toolbar-label">
                    {COLLECTION_LABELS[collection]} hierarchy
                  </span>
                  <div className="grid-toolbar-right">
                    <ColumnPicker
                      columns={available}
                      visible={columns ?? defaultColumns(available)}
                      onChange={changeColumns}
                      onReset={() => resetColumns(available)}
                    />
                  </div>
                </>
              )}
            />
          ) : (
            <DataGrid
              project={selectedProjectKey}
              collection={collection}
              filters={filters}
              reloadToken={listReloadToken}
              selectedId={selectedRowId}
              onSelectRow={handleSelectRow}
              onClearFilters={() => {
                clearScope()
                if (Object.keys(gridView.filters).length > 0) changeGridView({ ...gridView, filters: {} })
              }}
              sort={gridView.sort}
              desc={gridView.desc}
              onSortChange={(sort, desc) => changeGridView({ ...gridView, sort, desc })}
              // Not inside a drill-in scope: those rows belong to one parent record (a test set's
              // instances), and changing them en masse is Test Lab's job (P3), not a grid's.
              bulkEditable={!scope}
              onColumnsLoaded={resolveColumns}
              visibleColumns={columns ?? undefined}
              renderToolbar={(available) => (
                <>
                  <span className="grid-toolbar-label">
                    {COLLECTION_LABELS[collection]}
                    {folder && <span className="grid-toolbar-scope"> in {folder.name}</span>}
                    {scope && (
                      <span className="grid-toolbar-scope">
                        {' of '}
                        <button
                          type="button"
                          className="grid-toolbar-crumb"
                          onClick={leaveScope}
                          title={`Back to ${scope.parentLabel}`}
                        >
                          {scope.parentLabel}
                        </button>
                      </span>
                    )}
                  </span>
                  <div className="grid-toolbar-right">
                    <ExportCsv
                      project={selectedProjectKey}
                      collection={collection}
                      columns={(columns ?? defaultColumns(available))
                        .map((n) => available.find((c) => c.name === n))
                        .filter((c): c is GridColumn => c !== undefined)}
                      filters={filters}
                      sort={gridView.sort}
                      desc={gridView.desc}
                    />
                    <AlmFavorites
                      project={selectedProjectKey}
                      collection={collection}
                      columns={available}
                      view={gridView}
                      visibleColumns={columns ?? defaultColumns(available)}
                      writable={!!activeProject?.writable}
                      onApply={(view, cols) => {
                        changeGridView(view)
                        if (cols) changeColumns(cols)
                      }}
                    />
                    <FilterPanel
                      project={selectedProjectKey}
                      collection={collection}
                      columns={available}
                      view={gridView}
                      onChange={changeGridView}
                    />
                    <ColumnPicker
                      columns={available}
                      visible={columns ?? defaultColumns(available)}
                      onChange={changeColumns}
                      onReset={() => resetColumns(available)}
                    />
                  </div>
                </>
              )}
            />
          )}
        </main>

        <div
          ref={setPreviewSlot}
          className={sideClass('right', preview)}
          style={{
            ['--side-open' as string]: `min(${detailWidth + 1}px, calc(100vw - 32px))`,
            ['--side-top' as string]: `${previewTop}px`,
          }}
        >
        <div
          ref={preview.paneRef}
          className="app-side-panel"
          onPointerEnter={preview.onPointerEnter}
          onPointerLeave={preview.onPointerLeave}
          onFocus={preview.onFocus}
          // Esc from the preview goes back to the record's row. (Floating, useSidePane also closes it; with focus already
          // moved it leaves focus where this put it.) An editor's own Esc is preventDefault-ed and wins.
          onKeyDown={(e) => {
            if (e.key !== 'Escape' || e.defaultPrevented || isTyping(e.target)) return
            mainPane()?.querySelector<HTMLElement>('tbody tr[tabindex="0"]')?.focus()
          }}
        >
        <Splitter
          value={detailWidth}
          onChange={setDetailWidth}
          min={DETAIL_MIN}
          max={DETAIL_MAX}
          side="right"
          label="Resize detail pane"
        />

        <section
          className="app-pane app-pane-detail"
          // Never wider than the window leaves room for: open at 300% zoom it must still leave the main pane's edge.
          style={{ width: `min(${detailWidth}px, calc(100vw - 33px))` }}
          aria-label="Detail"
        >
          {creating ? (
            <RecordCreator
              project={selectedProjectKey}
              collection={collection}
              columns={availableColumns}
              // The current scope IS the parent — the tree node the grid is filtered to. For
              // `requirements` that node is itself a requirement; for `tests` it is a test folder.
              // Both are the right `parent-id`, which is why this reads the scope rather than
              // knowing anything about which collection parents which.
              // ALM's Unattached (probe 73) is a sentinel, not a folder: nothing is created into it.
              parentId={folder && !isUnattached(treeCollection, folder.id) ? folder.id : undefined}
              parentLabel={folder?.name}
              // ⚠️ Whether a parent is REQUIRED, not whether one happens to be selected. A tree
              // collection with no folder open cannot be created into at all: its root parent-id is
              // a sentinel, not a row, and posting against it 500s (probe 27) — which would then be
              // reported as an unknown outcome rather than the plain refusal it is.
              needsParent={treeCollection !== undefined}
              onCreated={(id) => {
                setCreating(false)
                setListReloadToken((n) => n + 1)
                // A null id is an unknown outcome: a record may exist and may not. Selecting
                // nothing is the honest result — the reloaded list is where to look.
                if (id) setSelectedRowId(id)
              }}
              onCancel={() => setCreating(false)}
            />
          ) : showTree && treeCollection && isUnattached(treeCollection, selectedRowId)
              && treeRowId === selectedRowId ? (
            <UnattachedNote
              collection={treeCollection}
              onList={() => {
                const row = unattachedRow(treeCollection, '')
                if (row) handleOpenInGrid(row)
              }}
            />
          ) : (
          <DetailPane
            project={selectedProjectKey}
            collection={
              showTree && treeCollection && treeRowId !== null
                && treeRowId === selectedRowId
                ? treeCollection
                : collection
            }
            entityId={selectedRowId}
            onNavigate={revealRecord}
            onDeleted={() => {
              // Selection first: leaving it set would send the pane straight back to ALM for a
              // record that is probably gone, and answer with "not found" where the user expects
              // the result of their own delete.
              setSelectedRowId(null)
              setListReloadToken((n) => n + 1)
            }}
            onMoved={() => {
              // The record stays selected; the list and tree re-read so it shows under its new parent.
              setListReloadToken((n) => n + 1)
            }}
            onDuplicated={(id) => {
              // The list must show the copy either way; select it when its id is known (an unknown outcome
              // without one leaves the original selected - the reloaded list is where to look).
              setListReloadToken((n) => n + 1)
              if (id) {
                pushHistory()
                setTreeRowId(null)
                setSelectedRowId(id)
                setRevealId(id)
              }
            }}
            onDrillIn={(rowsCollection, table, parentId, parentLabel) => {
              // The rows' OWN collection, never the table's targetCollection — that names the far
              // end a row links to, and filtering it by this scope column would 404.
              if (!isCollection(rowsCollection)) return
              drillIn({
                collection: rowsCollection,
                field: table.scopeField,
                parentId,
                fixed: table.scopeFixed,
                parentLabel,
                fromCollection: collection,
                fromId: parentId,
              })
            }}
          />
          )}
        </section>
        </div>
        </div>
        </>
        )}
      </div>
    </div>
  )
}

export default App

function mainPane(): HTMLElement | null {
  return document.getElementById('main')
}

/** A field taking text: shortcuts that are printable characters must not steal its keystrokes. */
function isTyping(target: EventTarget | null): boolean {
  return target instanceof HTMLElement && (target.isContentEditable || target.closest('input, textarea, select') !== null)
}

/**
 * Focus the place to work in a pane: the current module in the menu, the record's row in the records, the open
 * section in the preview - else the pane's first control, else the pane itself.
 */
function focusInto(pane: HTMLElement | null): void {
  if (!pane) return
  const target =
    pane.querySelector<HTMLElement>(
      'button.rail-module[tabindex="0"], tbody tr[tabindex="0"], [role="tab"][aria-selected="true"]',
    ) ??
    pane.querySelector<HTMLElement>(
      'button:not(:disabled), [href], input:not(:disabled), select, textarea, [tabindex="0"]',
    )
  ;(target ?? pane).focus()
}

/**
 * Jump to a record by its id - ALM's "Go to Requirement/Test/Defect" (user, 2026-12-04). Opens it in the current module
 * exactly as a link would; an id that does not exist shows the pane's own "not found", which says so plainly.
 */
function GoToId({ noun, onGo }: { noun: string; onGo: (id: string) => void }) {
  const [draft, setDraft] = useState('')
  const valid = /^\d+$/.test(draft.trim())
  return (
    <form
      className="app-goto"
      onSubmit={(e) => {
        e.preventDefault()
        if (!valid) return
        onGo(draft.trim())
        setDraft('')
      }}
    >
      <label className="sr-only" htmlFor="goto-id">
        Go to a {noun} record by ID
      </label>
      <input
        id="goto-id"
        className="field app-goto-input"
        inputMode="numeric"
        placeholder="Go to ID…"
        title={`Open a record of ${noun} by its ID`}
        value={draft}
        onChange={(e) => setDraft(e.target.value.replace(/[^\d]/g, ''))}
      />
    </form>
  )
}
