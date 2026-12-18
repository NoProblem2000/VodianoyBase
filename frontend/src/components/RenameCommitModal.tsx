import { useState } from 'react';
import { Pencil } from 'lucide-react';
import { api } from '../api/client';
import type { GraphCommit } from '../api/types';
import { shortHash } from '../lib/format';
import { useI18n } from '../i18n';
import { CommitMessageFields } from './CommitMessageFields';
import { Modal } from './Modal';
import { useToast } from './Toasts';

interface Props {
  commit: GraphCommit;
  onDone: () => void;
  onClose: () => void;
}

/** Edits a commit's summary/description. The commit hash, graph and database schemas stay unchanged. */
export function RenameCommitModal({ commit, onDone, onClose }: Props) {
  const { t } = useI18n();
  const toast = useToast();
  const lines = commit.message.split(/\r?\n/);
  const [message, setMessage] = useState(lines[0] ?? '');
  const [description, setDescription] = useState(
    [lines.slice(1).join('\n').trim(), (commit.description ?? '').trim()].filter(Boolean).join('\n\n'),
  );
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function save() {
    if (busy || !message.trim()) return;
    setBusy(true);
    setError(null);
    try {
      await api.renameCommit(commit.hash, message, description);
      toast.success(t('commit.renameDone', { hash: shortHash(commit.hash) }));
      onDone();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal
      title={t('commit.renameTitle')}
      subtitle={t('commit.renameSubtitle', { hash: shortHash(commit.hash) })}
      onClose={onClose}
      width="max-w-xl"
      footer={
        <>
          <span className="flex-1" />
          <button className="btn" onClick={onClose} disabled={busy}>
            {t('common.cancel')}
          </button>
          <button className="btn btn-primary" onClick={() => void save()} disabled={busy || !message.trim()}>
            <Pencil size={14} />
            {t('common.save')}
          </button>
        </>
      }
    >
      <div className="flex flex-col gap-3">
        <CommitMessageFields
          message={message}
          onMessageChange={setMessage}
          description={description}
          onDescriptionChange={setDescription}
          onSubmit={() => void save()}
          rows={5}
          autoFocus
        />
        {error && (
          <p className="rounded-md border border-red-800 bg-red-950/40 px-3 py-2 text-red-200">{error}</p>
        )}
        <p className="text-xs text-gray-500">{t('commit.renameHint')}</p>
      </div>
    </Modal>
  );
}
