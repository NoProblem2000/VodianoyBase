import {
  BookOpen,
  Camera,
  Database,
  Download,
  FolderGit2,
  GitBranchPlus,
  GitCompare,
  Globe,
  Info,
  LayoutGrid,
  Pin,
  RefreshCw,
  Send,
  Settings2,
  SlidersHorizontal,
} from 'lucide-react';
import type { EnvironmentView, PgVcStatus } from '../api/types';
import type { RefreshTiming } from '../hooks/useAppData';
import { LANGS, useI18n } from '../i18n';
import { SchemaQuickPicker } from './SchemaQuickPicker';

interface Props {
  environments: EnvironmentView[];
  activeEnv: EnvironmentView | null;
  status: PgVcStatus | null;
  loading: boolean;
  onSwitch: (id: string) => void;
  onManageEnvironments: () => void;
  onNewMigration: () => void;
  onExport: () => void;
  onSync: () => void;
  onRefresh: () => void;
  onAbout: () => void;
  onExportSnapshot: () => void;
  onCompareSnapshot: () => void;
  onMatrix: () => void;
  onIgnoreRules: () => void;
  onReferenceData: () => void;
  onGitExport: () => void;
  onDocs: () => void;
  /** duration of the last refresh, shown next to the refresh button */
  timing?: RefreshTiming | null;
  /** the tracked schemas of the active environment were changed in the quick selector */
  onSchemasChanged?: () => void;
}

/** "120 ms" / "1.4 s" */
function duration(ms: number, t: ReturnType<typeof useI18n>['t']): string {
  return ms < 1000 ? t('topBar.ms', { ms }) : t('topBar.seconds', { s: (ms / 1000).toFixed(1) });
}

export function TopBar(p: Props) {
  const { t } = useI18n();
  const ready = !!p.status?.reachable && !!p.status.initialized;
  return (
    <header className="flex min-h-12 shrink-0 flex-wrap items-center gap-x-3 gap-y-2 border-b border-kraken-line bg-kraken-panel px-3 py-1.5">
      <div className="flex items-center gap-2 pr-2">
        <svg width="22" height="22" viewBox="0 0 32 32" aria-hidden="true">
          <path d="M11 7v18M11 16c0-4 10-3 10-9" stroke="#2dd4bf" strokeWidth="2.5" fill="none" strokeLinecap="round" />
          <circle cx="11" cy="25" r="3" fill="#2dd4bf" />
          <circle cx="21" cy="7" r="3" fill="#a78bfa" />
          <circle cx="11" cy="16" r="3" fill="#2dd4bf" />
        </svg>
        <span className="text-[14px] font-semibold tracking-tight text-gray-100">VodianoyBase</span>
      </div>

      <div className="flex items-center gap-1 rounded-md border border-kraken-line bg-kraken-bg pl-2">
        <Database size={14} className="text-gray-500" />
        {p.activeEnv && <span className="h-2.5 w-2.5 rounded-full" style={{ background: p.activeEnv.colorBadge }} />}
        <select
          aria-label={t('topBar.currentEnvironment')}
          className="h-8 cursor-pointer bg-transparent pr-2 text-[13px] font-medium text-gray-100 focus:outline-none"
          value={p.activeEnv?.id ?? ''}
          onChange={(e) => p.onSwitch(e.target.value)}
          disabled={p.environments.length === 0}
        >
          {p.environments.length === 0 && <option value="">{t('topBar.noEnvironments')}</option>}
          {p.environments.map((env) => (
            <option key={env.id} value={env.id} className="bg-kraken-panel">
              {env.name}
            </option>
          ))}
        </select>
      </div>
      {p.activeEnv && p.status?.reachable && (
        <SchemaQuickPicker key={p.activeEnv.id} env={p.activeEnv} onChanged={() => p.onSchemasChanged?.()} />
      )}
      <button className="btn btn-ghost px-2" onClick={p.onManageEnvironments} title={t('topBar.manageEnvironments')}>
        <Settings2 size={16} />
        <span className="hidden lg:inline">{t('topBar.environments')}</span>
      </button>

      <div className="flex-1" />

      {p.timing && !p.loading && (
        <span
          className="hidden whitespace-nowrap text-[11px] text-gray-500 min-[1400px]:inline"
          data-testid="refresh-timing"
          title={[
            t('topBar.timingTotal', { time: duration(p.timing.totalMs, t) }),
            p.timing.introspectionMs !== null ? t('topBar.timingCatalog', { time: duration(p.timing.introspectionMs, t) }) : null,
            p.timing.serverMs !== null ? t('topBar.timingServer', { time: duration(p.timing.serverMs, t) }) : null,
          ]
            .filter(Boolean)
            .join('\n')}
        >
          {t('topBar.refreshedIn', { time: duration(p.timing.totalMs, t) })}
        </span>
      )}
      <button
        className="btn btn-ghost px-2"
        onClick={p.onRefresh}
        disabled={p.loading}
        title={p.timing ? `${t('topBar.refresh')} · ${t('topBar.refreshedIn', { time: duration(p.timing.totalMs, t) })}` : t('topBar.refresh')}
        aria-label={t('topBar.refresh')}
      >
        <RefreshCw size={15} className={p.loading ? 'animate-spin' : ''} />
      </button>
      <button className="btn" onClick={p.onNewMigration} disabled={!ready}>
        <GitBranchPlus size={15} />
        {t('topBar.newMigration')}
      </button>
      <button className="btn" onClick={p.onExport} disabled={!ready}>
        <Download size={15} />
        {t('topBar.export')}
      </button>
      <button className="btn" onClick={p.onSync} disabled={!ready || p.environments.length < 2}>
        <Send size={15} />
        {t('topBar.sync')}
      </button>
      <button
        className="btn px-2"
        onClick={p.onExportSnapshot}
        disabled={!p.status?.reachable}
        title={t('topBar.exportSnapshot')}
        aria-label={t('topBar.exportSnapshot')}
      >
        <Camera size={15} />
      </button>
      <button
        className="btn px-2 min-[2100px]:px-3"
        onClick={p.onCompareSnapshot}
        disabled={!p.status?.reachable}
        title={t('topBar.compareSnapshot')}
        aria-label={t('topBar.compareSnapshot')}
      >
        <GitCompare size={15} />
        <span className="hidden min-[2100px]:inline">{t('topBar.compareSnapshot')}</span>
      </button>
      <button
        className="btn px-2 min-[2200px]:px-3"
        onClick={p.onMatrix}
        disabled={p.environments.length === 0}
        title={t('topBar.matrix')}
        aria-label={t('topBar.matrix')}
      >
        <LayoutGrid size={15} />
        <span className="hidden min-[2200px]:inline">{t('topBar.matrix')}</span>
      </button>
      <button
        className="btn px-2"
        onClick={p.onGitExport}
        disabled={!p.status?.reachable}
        title={t('topBar.gitExport')}
        aria-label={t('topBar.gitExport')}
      >
        <FolderGit2 size={15} />
      </button>
      <button
        className="btn btn-ghost px-2"
        onClick={p.onReferenceData}
        disabled={!p.status?.reachable}
        title={t('topBar.referenceData')}
        aria-label={t('topBar.referenceData')}
      >
        <Pin size={15} />
      </button>
      <button
        className="btn btn-ghost px-2"
        onClick={p.onIgnoreRules}
        title={t('topBar.ignoreRules')}
        aria-label={t('topBar.ignoreRules')}
      >
        <SlidersHorizontal size={15} />
      </button>

      <span className="mx-0.5 h-6 w-px bg-kraken-line" aria-hidden="true" />
      <button className="btn btn-ghost px-2" onClick={p.onDocs} title={t('docs.title')} aria-label={t('topBar.docs')}>
        <BookOpen size={15} />
        <span className="hidden min-[2350px]:inline">{t('topBar.docs').replace(/^📖\s*/u, '')}</span>
      </button>
      <LanguageSwitch />
      <button className="btn btn-ghost px-2" onClick={p.onAbout} title={t('topBar.about')} aria-label={t('topBar.about')}>
        <Info size={16} />
      </button>
    </header>
  );
}

/** RU | EN: switches the whole UI instantly, the choice is kept in localStorage (pgvc_lang). */
function LanguageSwitch() {
  const { lang, setLang, t } = useI18n();
  return (
    <div className="flex items-center gap-1.5 text-gray-400" role="group" aria-label={t('language.label')} title={t('language.label')}>
      <Globe size={14} />
      <div className="flex overflow-hidden rounded-md border border-kraken-line">
        {LANGS.map((l) => (
          <button
            key={l}
            type="button"
            onClick={() => setLang(l)}
            aria-pressed={lang === l}
            title={t(`language.${l}`)}
            className={`px-1.5 py-0.5 text-[11px] font-semibold tracking-wide ${
              lang === l ? 'bg-teal-500/20 text-teal-300' : 'text-gray-400 hover:bg-kraken-hover hover:text-gray-200'
            }`}
          >
            {l.toUpperCase()}
          </button>
        ))}
      </div>
    </div>
  );
}
