import { useEffect, useState } from 'react';
import { Check, RotateCcw, TriangleAlert } from 'lucide-react';
import { api } from '../api/client';
import type { EnvironmentView, RollbackPlan, RollbackResult } from '../api/types';
import { firstLine, shortHash } from '../lib/format';
import { Modal } from './Modal';
import { SqlEditor } from './SqlEditor';
import { useI18n } from '../i18n';
import { useToast } from './Toasts';

interface Props {
  env: EnvironmentView;
  targetHash: string;
  onDone: (result: RollbackResult) => void;
  onClose: () => void;
}

export function RollbackModal({ env, targetHash, onDone, onClose }: Props) {
  const toast = useToast();
  const { t, tn } = useI18n();
  const [plan, setPlan] = useState<RollbackPlan | null>(null);
  const [sql, setSql] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [allowDirty, setAllowDirty] = useState(false);
  const [skipVerification, setSkipVerification] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .rollbackPlan(env.id, targetHash)
      .then((p) => {
        setPlan(p);
        setSql(p.rollbackSql);
      })
      .catch((e: Error) => setError(e.message));
  }, [env.id, targetHash]);

  async function rollback() {
    if (!plan) return;
    setBusy(true);
    try {
      const result = await api.rollback(env.id, {
        targetHash,
        customRollbackSql: sql === plan.rollbackSql ? null : sql,
        allowDirty,
        skipVerification,
      });
      const applied = result.appliedCommits.length;
      if (!result.executedSql.trim()) {
        toast.success(t('rollback.doneNoSql', { env: env.name, hash: shortHash(result.newHead) }));
      } else {
        toast.success(
          applied > 0
          ? t('rollback.doneWithApply', {
              env: env.name,
              hash: shortHash(result.newHead),
              reverts: tn('plural.commits', result.revertedCommits.length),
              applies: tn('plural.commits', applied),
            })
          : t('rollback.done', {
              env: env.name,
              hash: shortHash(result.newHead),
              commits: tn('plural.commits', result.revertedCommits.length),
            }),
        );
      }
      onDone(result);
    } catch (e) {
      toast.error((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal
      title={t('rollback.title', { env: env.name, hash: shortHash(targetHash) })}
      subtitle={t('rollback.subtitle')}
      onClose={onClose}
      width="max-w-5xl"
      footer={
        <>
          <label className="flex items-center gap-2 text-xs text-gray-400">
            <input type="checkbox" checked={allowDirty} onChange={(e) => setAllowDirty(e.target.checked)} />
            {t('rollback.allowDirty')}
          </label>
          <label className="flex items-center gap-2 text-xs text-gray-400">
            <input type="checkbox" checked={skipVerification} onChange={(e) => setSkipVerification(e.target.checked)} />
            {t('common.skipVerification')}
          </label>
          <span className="flex-1" />
          <button className="btn" onClick={onClose}>
            {t('common.cancel')}
          </button>
          <button className="btn btn-danger" onClick={() => void rollback()} disabled={!plan || busy}>
            <RotateCcw size={14} />{' '}
            {busy ? t('rollback.rollingBack') : plan?.noSqlRequired ? t('rollback.confirmNoSql') : t('rollback.confirm')}
          </button>
        </>
      }
    >
      {error && <p className="rounded-md border border-red-800 bg-red-950/40 px-3 py-2 text-red-200">{error}</p>}
      {plan && (
        <div className="flex flex-col gap-3">
          {plan.noSqlRequired ? (
            <div className="flex items-start gap-2 rounded-md border border-teal-800 bg-teal-950/30 px-3 py-2 text-[12.5px] text-teal-100">
              <Check size={15} className="mt-0.5 shrink-0 text-teal-300" />
              <div>{t('rollback.noSql', { hash: shortHash(targetHash) })}</div>
            </div>
          ) : (
            <div className="flex items-start gap-2 rounded-md border border-amber-800 bg-amber-950/30 px-3 py-2 text-[12.5px] text-amber-200">
              <TriangleAlert size={15} className="mt-0.5 shrink-0" />
              <div>
                {plan.commitsToApply.length > 0
                  ? t('rollback.warningOtherLine', {
                      reverts: tn('plural.commits', plan.commitsToRevert.length),
                      applies: tn('plural.commits', plan.commitsToApply.length),
                      env: env.name,
                      hash: shortHash(targetHash),
                    })
                  : t('rollback.warning', {
                      commits: tn('plural.commits', plan.commitsToRevert.length),
                      env: env.name,
                      hash: shortHash(targetHash),
                    })}
              </div>
            </div>
          )}
          {plan.commitsToRevert.length > 0 && (
            <section>
              {plan.commitsToApply.length > 0 && (
                <h3 className="mb-1 text-xs text-gray-400">{t('rollback.revertsTitle')}</h3>
              )}
              <ol className="rounded-md border border-kraken-line px-3 py-1.5">
                {plan.commitsToRevert.map((c) => (
                  <li key={c.hash} className="flex gap-3 py-0.5">
                    <span className="font-mono text-gray-400">{shortHash(c.hash)}</span>
                    <span className="truncate">{firstLine(c.message)}</span>
                    <span className="ml-auto shrink-0 text-gray-500">{c.author}</span>
                  </li>
                ))}
              </ol>
            </section>
          )}
          {plan.commitsToApply.length > 0 && (
            <section>
              <h3 className="mb-1 text-xs text-gray-400">{t('rollback.appliesTitle')}</h3>
              <ol className="rounded-md border border-kraken-line px-3 py-1.5">
                {plan.commitsToApply.map((c) => (
                  <li key={c.hash} className="flex gap-3 py-0.5">
                    <span className="font-mono text-gray-400">{shortHash(c.hash)}</span>
                    <span className="truncate">{firstLine(c.message)}</span>
                    <span className="ml-auto shrink-0 text-gray-500">{c.author}</span>
                  </li>
                ))}
              </ol>
            </section>
          )}
          {!plan.noSqlRequired && (
            <div>
              <div className="mb-1.5 flex items-center gap-2">
                <span className="panel-title">{t('rollback.script')}</span>
                {sql !== plan.rollbackSql && (
                  <>
                    <span className="text-xs text-amber-300">{t('common.edited')}</span>
                    <button className="text-xs text-gray-400 underline hover:text-gray-200" onClick={() => setSql(plan.rollbackSql)}>
                      {t('common.reset')}
                    </button>
                  </>
                )}
              </div>
              <div className="h-[340px] overflow-hidden rounded-md border border-kraken-line">
                <SqlEditor value={sql} onChange={setSql} />
              </div>
            </div>
          )}
        </div>
      )}
    </Modal>
  );
}
