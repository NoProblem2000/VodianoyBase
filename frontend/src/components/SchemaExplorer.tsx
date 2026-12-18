import { useMemo, useState } from 'react';
import { Braces, ChevronDown, ChevronRight, Eye, Hash, Layers, ListOrdered, Loader2, Puzzle, Search, Table2 } from 'lucide-react';
import type { ChangeItem, ChangeType, DatabaseSnapshot, TableModel } from '../api/types';
import { relationIndicators } from '../lib/changes';
import { useI18n, type TKey } from '../i18n';
import { ChangeBadge } from './Badges';

interface Props {
  snapshot: DatabaseSnapshot | null;
  changes: ChangeItem[];
  /** fresh snapshot data is on its way: show the animated placeholder instead of misleading zero counts */
  loading: boolean;
}

type GroupId = 'tables' | 'partitions' | 'views' | 'sequences' | 'functions' | 'types' | 'extensions';

interface Entry {
  key: string;
  schema: string;
  name: string;
  hint?: string;
  change?: ChangeType;
  deleted?: boolean;
  table?: TableModel;
}

const GROUPS: { id: GroupId; label: TKey; icon: typeof Table2 }[] = [
  { id: 'tables', label: 'explorer.tables', icon: Table2 },
  { id: 'partitions', label: 'explorer.partitions', icon: Layers },
  { id: 'views', label: 'explorer.views', icon: Eye },
  { id: 'sequences', label: 'explorer.sequences', icon: Hash },
  { id: 'functions', label: 'explorer.functions', icon: Braces },
  { id: 'types', label: 'explorer.types', icon: ListOrdered },
  { id: 'extensions', label: 'explorer.extensions', icon: Puzzle },
];

export function SchemaExplorer({ snapshot, changes, loading }: Props) {
  const { t, tn } = useI18n();
  const [filter, setFilter] = useState('');
  const [collapsed, setCollapsed] = useState<Record<string, boolean>>({});
  const [openTable, setOpenTable] = useState<string | null>(null);

  const groups = useMemo(() => {
    const indicators = relationIndicators(changes);
    const result: Record<GroupId, Entry[]> = {
      tables: [],
      partitions: [],
      views: [],
      sequences: [],
      functions: [],
      types: [],
      extensions: [],
    };
    if (snapshot) {
      for (const [key, tbl] of Object.entries(snapshot.tables)) {
        const entry: Entry = { key, schema: tbl.schemaName, name: tbl.name, change: indicators.get(key), table: tbl };
        if (tbl.parentTable) {
          result.partitions.push({ ...entry, hint: `↳ ${tbl.parentTable.split('.').slice(1).join('.')}` });
        } else {
          const hint = [
            tbl.partitioned ? t('explorer.partitioned') : null,
            tbl.referenceData ? `📌 ${t('explorer.tracked', { rows: tbl.referenceData.rowCount })}` : null,
          ]
            .filter(Boolean)
            .join(' · ');
          result.tables.push({ ...entry, hint: hint || undefined });
        }
      }
      for (const [key, v] of Object.entries(snapshot.views)) {
        result.views.push({ key, schema: v.schemaName, name: v.name, change: indicators.get(key), hint: v.materialized ? t('explorer.materialized') : undefined });
      }
      for (const [key, s] of Object.entries(snapshot.sequences)) {
        result.sequences.push({ key, schema: s.schemaName, name: s.name, change: indicators.get(key), hint: s.dataType });
      }
      for (const [key, f] of Object.entries(snapshot.functions ?? {})) {
        result.functions.push({
          key,
          schema: f.schemaName,
          name: `${f.name}(${f.identityArguments})`,
          change: indicators.get(key),
          hint: f.kind === 'p' ? t('explorer.procedure') : f.resultType ?? undefined,
        });
      }
      for (const [key, e] of Object.entries(snapshot.enumTypes ?? {})) {
        result.types.push({ key, schema: e.schemaName, name: e.name, change: indicators.get(key), hint: e.values.join(', ') });
      }
      for (const [key, x] of Object.entries(snapshot.extensions ?? {})) {
        result.extensions.push({ key, schema: x.schemaName, name: x.name, change: indicators.get(key), hint: x.version });
      }
    }
    // objects deleted since HEAD are no longer in the live snapshot
    for (const c of changes) {
      if (c.changeType !== 'DELETED') continue;
      const [schema, ...rest] = c.objectName.split('.');
      const entry: Entry = { key: c.objectName, schema, name: rest.join('.'), change: 'DELETED', deleted: true };
      if (c.objectType === 'TABLE') result.tables.push(entry);
      if (c.objectType === 'PARTITION') result.partitions.push(entry);
      if (c.objectType === 'VIEW') result.views.push(entry);
      if (c.objectType === 'SEQUENCE') result.sequences.push(entry);
      if (c.objectType === 'FUNCTION' || c.objectType === 'PROCEDURE') result.functions.push(entry);
      if (c.objectType === 'TYPE') result.types.push(entry);
      if (c.objectType === 'EXTENSION') result.extensions.push({ ...entry, schema: '', name: c.objectName });
    }
    const needle = filter.trim().toLowerCase();
    for (const id of Object.keys(result) as GroupId[]) {
      result[id] = result[id]
        .filter((e) => !needle || e.key.toLowerCase().includes(needle))
        .sort((a, b) => a.key.localeCompare(b.key));
    }
    return result;
  }, [snapshot, changes, filter, t]);

  const tableSchemas = useMemo(() => {
    const bySchema = new Map<string, Entry[]>();
    for (const entry of groups.tables) {
      const bucket = bySchema.get(entry.schema);
      if (bucket) bucket.push(entry);
      else bySchema.set(entry.schema, [entry]);
    }
    return [...bySchema.entries()]
      .sort(([a], [b]) => a.localeCompare(b))
      .map(([schema, entries]) => ({ schema, entries }));
  }, [groups.tables]);

  function renderEntry(e: Entry, showSchema: boolean, padding: string) {
    return (
      <li key={e.key}>
        <button
          className={`flex w-full items-center gap-2 rounded py-[3px] ${padding} pr-1.5 text-left hover:bg-kraken-hover`}
          onClick={() => e.table && setOpenTable(openTable === e.key ? null : e.key)}
          title={e.key}
        >
          <span className={`min-w-0 flex-1 truncate ${e.deleted ? 'text-gray-500 line-through' : ''}`}>
            {showSchema && e.schema && <span className="text-gray-500">{e.schema}.</span>}
            <span className="text-gray-200">{e.name}</span>
            {e.hint && <span className="ml-1.5 text-[11px] text-gray-500">{e.hint}</span>}
          </span>
          {e.change ? <ChangeBadge type={e.change} /> : <span className="w-[18px]" />}
        </button>
        {openTable === e.key && e.table && (
          <ul className={`mb-1 ${showSchema ? 'ml-9' : 'ml-12'} border-l border-kraken-line pl-2`}>
            {Object.values(e.table.columns)
              .sort((a, b) => a.attnum - b.attnum)
              .map((c) => (
                <li key={c.name} className="flex gap-2 py-px text-[12px]">
                  <span className="truncate text-gray-300">{c.name}</span>
                  <span className="ml-auto shrink-0 font-mono text-[11px] text-gray-500">
                    {c.dataType}
                    {c.nullable ? '' : ` ${t('explorer.notNull')}`}
                  </span>
                </li>
              ))}
          </ul>
        )}
      </li>
    );
  }

  return (
    <section className="flex min-h-0 flex-1 flex-col" aria-label={t('explorer.title')}>
      <div className="flex items-center justify-between px-3 pb-2 pt-3">
        <h2 className="panel-title">{t('explorer.title')}</h2>
        {loading ? (
          <span className="flex items-center gap-1 text-[11px] text-teal-300" role="status">
            <Loader2 size={12} className="animate-spin" aria-hidden="true" />
            {t('explorer.loading')}
          </span>
        ) : (
          snapshot && <span className="text-[11px] text-gray-500">{tn('plural.schemas', snapshot.schemas.length)}</span>
        )}
      </div>
      <div className="relative mx-3 mb-2">
        <Search size={13} className="pointer-events-none absolute left-2.5 top-2.5 text-gray-500" />
        <input
          className="input pl-8"
          placeholder={t('explorer.filter')}
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
          aria-label={t('explorer.filterLabel')}
        />
      </div>
      <div className="min-h-0 flex-1 overflow-auto px-1.5 pb-2" aria-busy={loading}>
        {loading ? (
          <ExplorerSkeleton />
        ) : !snapshot ? (
          <p className="px-2 py-1 text-gray-500">{t('explorer.noSchema')}</p>
        ) : (
          GROUPS.map(({ id, label, icon: Icon }) => {
            const entries = groups[id];
            const isCollapsed = collapsed[id] ?? false;
            return (
              <div key={id} className="mb-1">
                <button
                  className="flex w-full items-center gap-1.5 rounded px-1.5 py-1 text-left text-gray-300 hover:bg-kraken-hover"
                  onClick={() => setCollapsed({ ...collapsed, [id]: !isCollapsed })}
                >
                  {isCollapsed ? <ChevronRight size={13} /> : <ChevronDown size={13} />}
                  <Icon size={13} className="text-gray-500" />
                  <span className="font-medium">{t(label)}</span>
                  <span className="ml-auto text-[11px] text-gray-500">{entries.length}</span>
                </button>
                {!isCollapsed && (
                  id === 'tables' ? (
                    <ul>
                      {tableSchemas.map(({ schema, entries: schemaEntries }) => {
                        const schemaKey = `schema:${schema}`;
                        const schemaCollapsed = collapsed[schemaKey] ?? false;
                        return (
                          <li key={schema}>
                            <button
                              className="flex w-full items-center gap-1 rounded py-[3px] pl-5 pr-1.5 text-left text-gray-400 hover:bg-kraken-hover"
                              onClick={() => setCollapsed({ ...collapsed, [schemaKey]: !schemaCollapsed })}
                              data-testid="explorer-schema-group"
                            >
                              {schemaCollapsed ? <ChevronRight size={11} /> : <ChevronDown size={11} />}
                              <span className="min-w-0 truncate font-medium">{schema || '—'}</span>
                              <span className="ml-auto text-[11px] text-gray-500">{schemaEntries.length}</span>
                            </button>
                            {!schemaCollapsed && (
                              <ul>{schemaEntries.map((e) => renderEntry(e, false, 'pl-10'))}</ul>
                            )}
                          </li>
                        );
                      })}
                    </ul>
                  ) : (
                    <ul>{entries.map((e) => renderEntry(e, true, 'pl-7'))}</ul>
                  )
                )}
              </div>
            );
          })
        )}
      </div>
    </section>
  );
}

/** Pulsing group placeholders shown while the live schema snapshot is being loaded. */
function ExplorerSkeleton() {
  const { t } = useI18n();
  return (
    <div className="animate-pulse" aria-hidden="true" data-testid="schema-explorer-skeleton">
      {GROUPS.map(({ id, label, icon: Icon }) => (
        <div key={id} className="mb-1">
          <div className="flex w-full items-center gap-1.5 px-1.5 py-1">
            <ChevronRight size={13} className="text-gray-700" />
            <Icon size={13} className="text-gray-600" />
            <span className="font-medium text-gray-500">{t(label)}</span>
            <span className="ml-auto h-2.5 w-5 rounded-full bg-kraken-raised" />
          </div>
          <div className="mb-1 ml-7 border-l border-kraken-line pl-2">
            <div className="my-1 h-2.5 w-2/3 rounded bg-kraken-raised" />
            <div className="mb-1 h-2.5 w-1/2 rounded bg-kraken-raised" />
          </div>
        </div>
      ))}
    </div>
  );
}
