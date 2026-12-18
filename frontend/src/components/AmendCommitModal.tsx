import { useEffect, useState } from 'react';
import { Combine, Loader2, TriangleAlert } from 'lucide-react';
import { api } from '../api/client';
import type { CommitResult, EnvironmentView } from '../api/types';
import { shortHash } from '../lib/format';
import { useI18n } from '../i18n';
import { CommitMessageFields } from './CommitMessageFields';
import { Modal } from './Modal';
import { useToast } from './Toasts';

interface Props {
  env: EnvironmentView;
  headHash: string;
  totalChanges: number;
  /** selected working-tree changes to add; null means all changes */
  changeIndexes: number[] | null;
  onDone: (result: CommitResult) => void;
  onClose: () => void;
}

/**
 * git commit --amend for the active environment: adds the current working-tree changes (all or selected) to HEAD.
 * The amended commit has HEAD's parent and author and replaces HEAD; the old commit stays in the history.
 */
export function AmendCommitModal({ env, headHash, totalChanges, changeIndexes, onDone, onClose }: Props) {
  const { t } = useI18n();
  const toast = useToast();
  const [message, setMessage] = useState('');
  const [description, setDescription] = useState('');
  const [author, setAuthor] = useState('');
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    setLoaded(false);
    setError(null);
    api
      .commitDetails(env.id, headHash)
      .then((details) => {
        if (cancelled) return;
        const lines = details.message.split(/\r?\n/);
        setMessage(lines[0] ?? '');
        setDescription(
          [lines.slice(1).join('\n').trim(), (details.description ?? '').trim()].filter(Boolean).join('\n\n'),
        );
        setAuthor(details.author);
        setLoaded(true);
      })
      .catch((e: Error) => !cancelled && setError(e.message));
    return () => {
      cancelled = true;
    };
  }, [env.id, headHash]);

  async function amend() {
    if (busy || !loaded || !message.trim()) return;
    setBusy(true);
    setError(null);
    try {
      const result = await api.amend(env.id, {
        message: message.trim(),
        description,
        expectedHead: headHash,
        changeIndexes,
        expectedTotalChanges: totalChanges,
      });
      toast.success(t('amend.done', { hash: shortHash(result.commit.hash), message: result.commit.message }));
      onDone(result);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  const selected = changeIndexes ? changeIndexes.length : totalChanges;
  const partial = selected < totalChanges;

  return (
    <Modal
      title={t('amend.title')}
      subtitle={t('amend.subtitle', { hash: shortHash(headHash) })}
      onClose={onClose}
      width="max-w-xl"
      footer={
        <>
          <span className="flex-1" />
          <button className="btn" onClick={onClose} disabled={busy}>
            {t('common.cancel')}
          </button>
          <button className="btn btn-primary" onClick={() => void amend()} disabled={busy || !loaded || !message.trim()}>
            <Combine size={14} />
            {busy ? t('amend.running') : t('amend.confirm')}
          </button>
        </>
      }
    >
      <div className="flex flex-col gap-3">
        <div className="flex items-start gap-2 rounded-md border border-amber-800 bg-amber-950/30 px-3 py-2 text-[12.5px] text-amber-200">
          <TriangleAlert size={15} className="mt-0.5 shrink-0" />
          <div>{t(partial ? 'amend.infoPartial' : 'amend.info', { hash: shortHash(headHash), selected, total: totalChanges })}</div>
        </div>
        {error && (
          <p className="rounded-md border border-red-800 bg-red-950/40 px-3 py-2 text-red-200">{error}</p>
        )}
        {!loaded && !error && (
          <p className="flex items-center gap-2 text-gray-400">
            <Loader2 size={14} className="animate-spin" />
            {t('amend.loading')}
          </p>
        )}
        {loaded && (
          <>
            <CommitMessageFields
              message={message}
              onMessageChange={setMessage}
              description={description}
              onDescriptionChange={setDescription}
              onSubmit={() => void amend()}
              rows={4}
              autoFocus
            />
            <p className="text-xs text-gray-500">{t('amend.authorNote', { author })}</p>
            <p className="text-xs text-gray-500">{t('amend.sqlNote')}</p>
          </>
        )}
      </div>
    </Modal>
  );
}
