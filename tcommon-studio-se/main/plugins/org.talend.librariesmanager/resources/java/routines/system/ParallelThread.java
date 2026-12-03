package routines.system;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Worker of a {@link ParallelThreadPool}: runs an output component on the row buffers handed over by the main flow
 * ("Enable parallel execution" on an output component).
 * <p>
 * The generated job code extends this class and writes its {@code run()} method: the output component is started
 * once, then loops on {@link #takeBuffer()} until it returns {@code null}.
 * <p>
 * Each worker has its own view of the job globalMap, so that workers never write concurrently to the job map. The
 * values written by a worker are reported to the job map by {@link ParallelThreadPool#mergeGlobalMaps()} once the
 * worker is terminated.
 */
public class ParallelThread extends Thread {

    /**
     * Private view of the job globalMap. The name matters: the generated code of the components run by the worker
     * refers to "globalMap".
     */
    protected Map<String, Object> globalMap;

    /** Lock shared by all the workers of a pool, for the components which need to serialize an action. */
    protected Object[] lockWrite;

    public Integer errorCode = null;

    public String status = ""; //$NON-NLS-1$

    /** Set by the pool when the worker is started. */
    volatile ParallelThreadPool pool;

    private final Object handOff = new Object();

    /** Buffer waiting to be processed, guarded by handOff. */
    private List<?> pending;

    /** No other buffer will be handed over, guarded by handOff. */
    private boolean noMoreBuffers;

    /** True while this worker processes a buffer. Only used by the worker itself. */
    private boolean working;

    public ParallelThread(Map<String, Object> globalMap, Object[] lockWrite) {
        this.lockWrite = lockWrite;
        this.globalMap = new LocalGlobalMap(globalMap);
    }

    /**
     * Hands a buffer over to this worker. Called by the main flow, only for a new worker or for a worker returned by
     * {@link ParallelThreadPool#getFreeThread()}.
     */
    public void putBuffer(List<?> buffer) {
        synchronized (handOff) {
            if (!noMoreBuffers) {
                pending = buffer;
                handOff.notifyAll();
            }
        }
    }

    /**
     * Called by the worker: releases the buffer just processed and waits for the next one.
     *
     * @return the next buffer, or null when the worker has to end
     */
    protected List<?> takeBuffer() throws InterruptedException {
        if (working) {
            working = false;
            ParallelThreadPool currentPool = pool;
            if (currentPool != null) {
                currentPool.release(this);
            }
        }
        synchronized (handOff) {
            while (pending == null && !noMoreBuffers) {
                handOff.wait();
            }
            List<?> buffer = pending;
            pending = null;
            working = buffer != null;
            return buffer;
        }
    }

    /**
     * Called by the worker between two rows: fails when the pool has been stopped, so that the worker does not go on
     * writing after the failure of the main flow or of another worker.
     */
    protected void checkStopped() {
        ParallelThreadPool currentPool = pool;
        if (currentPool != null && currentPool.isStopped()) {
            throw new IllegalStateException("Parallel execution stopped"); //$NON-NLS-1$
        }
    }

    /** No other buffer will come: the worker ends once the buffer already handed over is processed. */
    void endOfBuffers() {
        synchronized (handOff) {
            noMoreBuffers = true;
            handOff.notifyAll();
        }
    }

    /** The pool is stopped: the buffer not started yet is dropped. */
    void abort() {
        synchronized (handOff) {
            pending = null;
            noMoreBuffers = true;
            handOff.notifyAll();
        }
    }

    LocalGlobalMap getLocalGlobalMap() {
        return (LocalGlobalMap) globalMap;
    }

    /**
     * Copy of the job globalMap taken when the worker is created. Writes stay in the copy until
     * {@link #mergeIntoParent()}; from then on the map only relays to the job map, for the error handling code which
     * still holds it.
     */
    static final class LocalGlobalMap extends HashMap<String, Object> {

        private static final long serialVersionUID = 1L;

        private static final Object ABSENT = new Object();

        private final transient Map<String, Object> parent;

        /** Value of each key before its first modification by the worker. */
        private final transient Map<String, Object> before = new HashMap<String, Object>();

        private transient boolean tracking;

        private transient volatile boolean merged;

        LocalGlobalMap(Map<String, Object> parent) {
            this.parent = parent;
            synchronized (parent) {
                for (Map.Entry<String, Object> entry : parent.entrySet()) {
                    // the row buffers and the pools belong to the main flow
                    if (!entry.getKey().startsWith(ParallelThreadPool.KEY_PREFIX)) {
                        super.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            tracking = true;
        }

        private void remember(String key) {
            if (tracking && !before.containsKey(key)) {
                before.put(key, super.containsKey(key) ? super.get(key) : ABSENT);
            }
        }

        @Override
        public Object put(String key, Object value) {
            if (merged) {
                return parent.put(key, value);
            }
            remember(key);
            return super.put(key, value);
        }

        @Override
        public void putAll(Map<? extends String, ? extends Object> map) {
            for (Map.Entry<? extends String, ? extends Object> entry : map.entrySet()) {
                put(entry.getKey(), entry.getValue());
            }
        }

        @Override
        public Object remove(Object key) {
            if (merged) {
                return parent.remove(key);
            }
            if (key instanceof String) {
                remember((String) key);
            }
            return super.remove(key);
        }

        @Override
        public Object get(Object key) {
            return merged ? parent.get(key) : super.get(key);
        }

        @Override
        public boolean containsKey(Object key) {
            return merged ? parent.containsKey(key) : super.containsKey(key);
        }

        /**
         * Reports the modifications of the worker to the job map. Row counters are added up, as each worker only
         * counts its own rows; for any other key the last worker wins.
         */
        void mergeIntoParent() {
            if (merged) {
                return;
            }
            Map<String, Object> target = parent;
            synchronized (target) {
                for (Iterator<Map.Entry<String, Object>> it = before.entrySet().iterator(); it.hasNext();) {
                    Map.Entry<String, Object> entry = it.next();
                    String key = entry.getKey();
                    if (!super.containsKey(key)) {
                        target.remove(key);
                        continue;
                    }
                    Object now = super.get(key);
                    Object was = entry.getValue() == ABSENT ? null : entry.getValue();
                    if (isCounter(key, now) && (was == null || was.getClass() == now.getClass())) {
                        long added = ((Number) now).longValue() - (was == null ? 0L : ((Number) was).longValue());
                        Object current = target.get(key);
                        long total = added
                                + (current != null && current.getClass() == now.getClass() ? ((Number) current).longValue() : 0L);
                        target.put(key, now instanceof Integer ? (Object) Integer.valueOf((int) total) : (Object) Long.valueOf(total));
                    } else {
                        target.put(key, now);
                    }
                }
            }
            merged = true;
        }

        private static boolean isCounter(String key, Object value) {
            return key.indexOf(ParallelThreadPool.COUNTER_MARK) >= 0 && (value instanceof Integer || value instanceof Long);
        }
    }
}
