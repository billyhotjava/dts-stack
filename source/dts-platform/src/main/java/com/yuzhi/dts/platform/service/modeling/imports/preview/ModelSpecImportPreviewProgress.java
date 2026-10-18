package com.yuzhi.dts.platform.service.modeling.imports.preview;

/**
 * Progress of a preview running as a background job (S106 F4-T02).
 *
 * <p>The job sets a listener on its worker thread; the preview reports each evaluated model and stops at the next
 * model once cancellation is requested. A synchronous preview has no listener, so both calls are no-ops.
 */
public final class ModelSpecImportPreviewProgress {

    public interface Listener {
        void progress(int done, int total);

        boolean cancelRequested();
    }

    /** Thrown between models when the job was cancelled; nothing of the unfinished preview is persisted. */
    public static final class CancelledException extends RuntimeException {

        public CancelledException() {
            super("Model import preview was cancelled");
        }
    }

    private static final ThreadLocal<Listener> CURRENT = new ThreadLocal<>();

    private ModelSpecImportPreviewProgress() {}

    public static void run(Listener listener, Runnable action) {
        CURRENT.set(listener);
        try {
            action.run();
        } finally {
            CURRENT.remove();
        }
    }

    static void report(int done, int total) {
        Listener listener = CURRENT.get();
        if (listener == null) return;
        if (listener.cancelRequested()) throw new CancelledException();
        listener.progress(done, total);
    }
}
