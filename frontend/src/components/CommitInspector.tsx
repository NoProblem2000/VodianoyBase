import { useEffect, useState } from 'react';
import {
  ChevronDown,
  ChevronUp,
  Copy,
  Download,
  FileDown,
  FolderTree,
  List,
  Pencil,
  RotateCcw,
  Trash2,
  Undo2,
} from 'lucide-react';
import { api } from '../api/client';
import type { AuditLogEntry, CommitDetails, EnvironmentHead, GraphCommit, SchemaDiffResult } from '../api/types';
import { groupChanges } from '../lib/changeGroups';
import { formatDate, shortHash, timeOfDay } from '../lib/format';
import { loadSetting, saveSetting } from '../lib/storage';
import { EnvBadge } from './Badges';
import { ChangeList } from './ChangeList';
import { SqlEditor } from './SqlEditor';
import { Tabs } from './Tabs';
import { useI18n } from '../i18n';

interface Props {
  commit: GraphCommit;
  /** environment the commit details are read from */
  sourceEnvId: string;
  environments: EnvironmentHead[];
  activeEnvId: string | null;
  /** null when a rollback of the active environment to this commit is not possible */
  rollbackBlockedReason: string | null;
  /** null when the commit can be offered for deletion (not used by any environment's current history) */
  deleteBlockedReason: string | null;
  /** null when the commit can be reverted in the active environment (it is in its history) */
  revertBlockedReason: string | null;
  /** null when the commit can be renamed (all environments must be reachable) */
  renameBlockedReason: string | null;
  onRevert: () => void;
  onExportSingle: () => void;
  onRollback: () => void;
  onDelete: () => void;
  onRename: () => void;
  onExportSnapshot: () => void;
}

type Tab = 'changes' | 'up' | 'down' | 'snapshot' | 'ddl';
const CHANGE_GROUPING_KEY = 'pgvc.changeGrouping';

export function CommitInspector(p: Props) {
  const { t, locale } = useI18n();
  const [details, setDetails] = useState<CommitDetails | null>(null);
  const [changes, setChanges] = useState<SchemaDiffResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<Tab>('changes');
  const [grouped, setGrouped] = useState(() => loadSetting(CHANGE_GROUPING_KEY, 'grouped') !== 'flat');
  const [collapsedGroups, setCollapsedGroups] = useState<Set<string>>(new Set());

  useEffect(() => {
    saveSetting(CHANGE_GROUPING_KEY, grouped ? 'grouped' : 'flat');
  }, [grouped]);

  useEffect(() => {
    let cancelled = false;
    setDetails(null);
    setChanges(null);
    setError(null);
    Promise.all([api.commitDetails(p.sourceEnvId, p.commit.hash), api.commitChanges(p.sourceEnvId, p.commit.hash)])
      .then(([d, c]) => {
        if (!cancelled) {
          setDetails(d);
          setChanges(c);
        }
      })
      .catch((e: Error) => !cancelled && setError(e.message));
    return () => {
      cancelled = true;
    };
  }, [p.sourceEnvId, p.commit.hash, p.commit.message, p.commit.description]);

  const ddl: AuditLogEntry[] = Array.isArray(details?.ddlLogHistory) ? (details!.ddlLogHistory as AuditLogEntry[]) : [];
  const commitChanges = changes?.changes ?? [];
  const collapsibleGroupKeys = grouped
    ? groupChanges(commitChanges).filter((g) => g.indexes.length > 1).map((g) => g.key)
    : [];
  const allGroupsCollapsed = collapsibleGroupKeys.length > 0
    && collapsibleGroupKeys.every((key) => collapsedGroups.has(key));

  function toggleAllGroups() {
    const next = new Set(collapsedGroups);
    collapsibleGroupKeys.forEach((key) => (allGroupsCollapsed ? next.delete(key) : next.add(key)));
    setCollapsedGroups(next);
  }

  const message = p.commit.message.split('\n');
  // older commits kept details in further lines of the message
  const description = [message.slice(1).join('\n').trim(), (details?.description ?? p.commit.description ?? '').trim()]
    .filter(Boolean)
    .join('\n\n');

  return (
    <div className="flex h-full min-h-0 flex-col">
      <header className="border-b border-kraken-line px-4 py-3">
        <h2 className="break-words text-[15px] font-semibold text-gray-100">{message[0]}</h2>
        {description && (
          <p
            className="mt-1.5 max-h-40 overflow-auto whitespace-pre-wrap break-words rounded-md border border-kraken-line/70 bg-kraken-bg/60 px-2.5 py-1.5 text-[12.5px] leading-relaxed text-gray-300"
            data-testid="commit-description"
          >
            {description}
          </p>
        )}
        <dl className="mt-2.5 grid grid-cols-[96px_1fr] gap-x-3 gap-y-1 text-[12.5px]">
          <dt className="text-gray-500">{t('commit.commit')}</dt>
          <dd className="flex items-center gap-1.5">
            <span className="font-mono text-gray-200" title={p.commit.hash}>
              {shortHash(p.commit.hash, 12)}
            </span>
            <button
              className="text-gray-500 hover:text-gray-200"
              title={t('commit.copyHash')}
              onClick={() => void navigator.clipboard?.writeText(p.commit.hash)}
            >
              <Copy size={12} />
            </button>
          </dd>
          <dt className="text-gray-500">{t('commit.parent')}</dt>
          <dd className="font-mono text-gray-400">{shortHash(p.commit.parentHash, 12)}</dd>
          <dt className="text-gray-500">{t('commit.author')}</dt>
          <dd>{p.commit.author}</dd>
          <dt className="text-gray-500">{t('commit.date')}</dt>
          <dd>{formatDate(p.commit.createdAt, locale)}</dd>
          <dt className="text-gray-500">{t('commit.in')}</dt>
          <dd className="flex flex-wrap gap-1">
            {p.environments
              .filter((e) => p.commit.environments.includes(e.id))
              .map((e) => (
                <EnvBadge key={e.id} name={e.name} color={e.colorBadge} active={e.head === p.commit.hash} />
              ))}
          </dd>
        </dl>
      </header>

      <Tabs<Tab>
        tabs={[
          { id: 'changes', label: t('commit.changes'), count: changes?.changes.length },
          { id: 'up', label: t('common.upSql') },
          { id: 'down', label: t('common.downSql') },
          { id: 'snapshot', label: t('commit.snapshot') },
          { id: 'ddl', label: t('commit.ddlLog'), count: ddl.length },
        ]}
        active={tab}
        onChange={setTab}
      />
      <div className="relative min-h-0 flex-1">
        {error && <p className="m-4 rounded-md border border-red-800 bg-red-950/40 px-3 py-2 text-red-200">{error}</p>}
        {!error && !details && <p className="p-4 text-gray-500">{t('commit.loading')}</p>}
        {details && tab === 'changes' && (
          <div className="absolute inset-0 flex flex-col">
            {commitChanges.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5 border-b border-kraken-line/60 px-3 py-2">
                <span className="flex-1" />
                <div
                  className="flex overflow-hidden rounded-md border border-kraken-line"
                  role="group"
                  aria-label={t('workingTree.grouping')}
                >
                  <button
                    type="button"
                    className={`flex items-center gap-1 px-1.5 py-0.5 text-[11px] ${
                      !grouped
                        ? 'bg-teal-500/20 text-teal-200'
                        : 'text-gray-400 hover:bg-kraken-hover hover:text-gray-200'
                    }`}
                    onClick={() => setGrouped(false)}
                    aria-pressed={!grouped}
                    title={t('workingTree.flatList')}
                    aria-label={t('workingTree.flatList')}
                  >
                    <List size={12} />
                  </button>
                  <button
                    type="button"
                    className={`flex items-center gap-1 border-l border-kraken-line px-1.5 py-0.5 text-[11px] ${
                      grouped
                        ? 'bg-teal-500/20 text-teal-200'
                        : 'text-gray-400 hover:bg-kraken-hover hover:text-gray-200'
                    }`}
                    onClick={() => setGrouped(true)}
                    aria-pressed={grouped}
                    title={t('workingTree.groupByEntity')}
                    aria-label={t('workingTree.groupByEntity')}
                  >
                    <FolderTree size={12} />
                  </button>
                </div>
                {grouped && collapsibleGroupKeys.length > 0 && (
                  <button
                    type="button"
                    className="flex items-center gap-1 rounded-md border border-kraken-line px-1.5 py-0.5 text-[11px] text-gray-400 hover:bg-kraken-hover hover:text-gray-100"
                    onClick={toggleAllGroups}
                    title={allGroupsCollapsed ? t('workingTree.expandAllGroups') : t('workingTree.collapseAllGroups')}
                    aria-label={allGroupsCollapsed ? t('workingTree.expandAllGroups') : t('workingTree.collapseAllGroups')}
                    data-testid="commit-toggle-all-groups"
                  >
                    {allGroupsCollapsed ? <ChevronDown size={12} /> : <ChevronUp size={12} />}
                    {allGroupsCollapsed ? t('workingTree.expandAllGroups') : t('workingTree.collapseAllGroups')}
                  </button>
                )}
              </div>
            )}
            <div className="min-h-0 flex-1 overflow-auto px-3 py-1">
              <ChangeList
                changes={commitChanges}
                emptyText={t('commit.noChanges')}
                grouped={grouped}
                collapsedGroups={collapsedGroups}
                onCollapsedGroupsChange={setCollapsedGroups}
              />
            </div>
          </div>
        )}
        {details && tab === 'up' && <SqlEditor value={details.upSql} readOnly />}
        {details && tab === 'down' && <SqlEditor value={details.downSql} readOnly />}
        {details && tab === 'snapshot' && (
          <SqlEditor value={JSON.stringify(details.schemaSnapshot, null, 2)} language="json" readOnly />
        )}
        {details && tab === 'ddl' && (
          <ol className="absolute inset-0 overflow-auto px-4 py-2">
            {ddl.length === 0 && (
              <li className="text-gray-500">{t('commit.noDdl')}</li>
            )}
            {ddl.map((e) => (
              <li key={e.id} className="border-b border-kraken-line/50 py-2">
                <div className="flex items-center gap-2">
                  <span
                    className={`rounded px-1.5 py-px text-[10.5px] font-semibold ${
                      e.eventType === 'sql_drop' ? 'bg-red-950 text-red-300' : 'bg-sky-950 text-sky-300'
                    }`}
                  >
                    {e.commandTag}
                  </span>
                  <span className="font-mono text-[12px]">{e.objectIdentity}</span>
                  <span className="ml-auto text-[11px] text-gray-500">
                    {e.dbUser}, {timeOfDay(e.executedAt, locale)}
                  </span>
                </div>
                <pre className="mt-1 max-h-24 overflow-auto whitespace-pre-wrap font-mono text-[11.5px] text-gray-400">
                  {e.rawQuery}
                </pre>
              </li>
            ))}
          </ol>
        )}
      </div>

      <footer className="flex flex-wrap items-center gap-2 border-t border-kraken-line px-4 py-3">
        <button className="btn" onClick={p.onExportSingle}>
          <Download size={14} /> {t('commit.exportSingle')}
        </button>
        <button className="btn" onClick={p.onExportSnapshot} title={t('commit.exportSnapshotTitle')}>
          <FileDown size={14} /> {t('commit.exportSnapshot')}
        </button>
        <button
          className="btn"
          onClick={p.onRename}
          disabled={p.renameBlockedReason !== null}
          title={p.renameBlockedReason ?? t('commit.renameHint')}
        >
          <Pencil size={14} /> {t('commit.rename')}
        </button>
        <span className="flex-1" />
        <button
          className="btn"
          onClick={p.onRevert}
          disabled={p.revertBlockedReason !== null}
          title={p.revertBlockedReason ?? t('commit.revertTitle')}
        >
          <Undo2 size={14} /> {t('commit.revert')}
        </button>
        <button
          className="btn btn-ghost text-red-300 hover:text-red-200"
          onClick={p.onDelete}
          disabled={p.deleteBlockedReason !== null}
          title={p.deleteBlockedReason ?? t('commit.deleteTitle')}
        >
          <Trash2 size={14} /> {t('commit.delete')}
        </button>
        <button
          className="btn btn-danger"
          onClick={p.onRollback}
          disabled={p.rollbackBlockedReason !== null}
          title={p.rollbackBlockedReason ?? t('commit.rollbackTitle')}
        >
          <RotateCcw size={14} /> {t('commit.rollback')}
        </button>
      </footer>
    </div>
  );
}
