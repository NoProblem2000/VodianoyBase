import { useEffect, useState } from 'react';
import { GitBranch, Info } from 'lucide-react';
import { api } from '../api/client';
import type { EnvironmentView, SoftResetPlan, SoftResetResult } from '../api/types';
import { firstLine, shortHash } from '../lib/format';
import { Modal } from './Modal';
import { useI18n } from '../i18n';
import { useToast } from './Toasts';

interface Props {
  env: EnvironmentView;
  targetHash: string;
  onDone: (result: SoftResetResult) => void;
  onClose: () => void;
}

/**
 * Soft reset of the active branch: HEAD moves to the target commit while the live schema and data stay as they are.
 * The schema difference against the new HEAD then appears as uncommitted changes in the Working Tree.
 */
export function SoftResetModal({ env, targetHash, onDone, onClose }: Props) {
  const toast = useToast();
  const { t } = useI18n();
  const [plan, setPlan] = useState<SoftResetPlan | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api
      .softResetPlan(env.id, targetHash)
      .then(setPlan)
      .catch((e: Error) => setError(e.message));
  }, [env.id, targetHash]);

  async function run() {
    if (!plan) return;
    setBusy(true);
    try {
      const result = await api.softReset(env.id, {
        targetHash: plan.target.hash,
        expectedHead: plan.head,
      });
      toast.success(t('softReset.done', { env: env.name, hash: shortHash(result.newHead) }));
      onDone(result);
    } catch (e) {
      toast.error((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal
      title={t('softReset.title')}
      subtitle={
        plan
          ? t('softReset.subtitle', {
              env: env.name,
              head: shortHash(plan.head),
              hash: shortHash(plan.target.hash),
              message: firstLine(plan.target.message),
            })
          : env.name
      }
      onClose={onClose}
      width="max-w-3xl"
      footer={
        <>
          <span className="flex-1" />
          <button className="btn" onClick={onClose}>
            {t('common.cancel')}
          </button>
          <button className="btn btn-primary" onClick={() => void run()} disabled={!plan || busy}>
            <GitBranch size={14} /> {busy ? t('softReset.running') : t('softReset.run')}
          </button>
        </>
      }
    >
      {error && <p className="rounded-md border border-red-800 bg-red-950/40 px-3 py-2 text-red-200">{error}</p>}
      {!plan && !error && <p className="text-gray-500">{t('common.loading')}</p>}
      {plan && (
        <div className="flex flex-col gap-3">
          <p className="flex items-start gap-2 rounded-md border border-sky-800 bg-sky-950/30 px-3 py-2 text-[12.5px] text-sky-100">
            <Info size={15} className="mt-0.5 shrink-0" />
            <span>{t('softReset.info', { env: env.name, hash: shortHash(plan.target.hash) })}</span>
          </p>
          {plan.commitsToLeave.length > 0 && (
            <section>
              <h3 className="mb-1 text-xs text-gray-400">{t('softReset.leaving')}</h3>
              <ol className="rounded-md border border-kraken-line px-3 py-1.5">
                {plan.commitsToLeave.map((c) => (
                  <li key={c.hash} className="flex gap-3 py-0.5">
                    <span className="font-mono text-gray-400">{shortHash(c.hash)}</span>
                    <span className="truncate">{firstLine(c.message)}</span>
                    <span className="ml-auto shrink-0 text-gray-500">{c.author}</span>
                  </li>
                ))}
              </ol>
            </section>
          )}
          {plan.commitsToEnter.length > 0 && (
            <section>
              <h3 className="mb-1 text-xs text-gray-400">{t('softReset.entering')}</h3>
              <ol className="rounded-md border border-kraken-line px-3 py-1.5">
                {plan.commitsToEnter.map((c) => (
                  <li key={c.hash} className="flex gap-3 py-0.5">
                    <span className="font-mono text-gray-400">{shortHash(c.hash)}</span>
                    <span className="truncate">{firstLine(c.message)}</span>
                    <span className="ml-auto shrink-0 text-gray-500">{c.author}</span>
                  </li>
                ))}
              </ol>
            </section>
          )}
          <p className="text-xs text-gray-500">{t('softReset.otherEnvs')}</p>
        </div>
      )}
    </Modal>
  );
}
