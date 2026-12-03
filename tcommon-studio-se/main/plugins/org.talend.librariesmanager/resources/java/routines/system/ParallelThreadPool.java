package routines.system;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/**
 * Pool of the workers which run a parallelized output component ("Enable parallel execution" on an output component).
 * <p>
 * The main flow groups its rows in buffers and hands each buffer over to a worker: to a new one while the pool is not
 * full, then to the first worker which has finished its buffer. The main flow waits when all the workers are busy,
 * so at most one buffer per worker plus the one being filled are kept in memory.
 * <p>
 * The first failure stops the pool: the workers end without starting another buffer and the main flow gets the
 * failure back with {@link #getError()}.
 */
public class ParallelThreadPool {

    /** Prefix of the globalMap keys used by the generated code to share the pool, its lock and the current buffer. */
    public static final String KEY_PREFIX = "PARALLEL_FLOW_"; //$NON-NLS-1$

    /** The globalMap keys of the row counters of a component contain this mark. */
    static final String COUNTER_MARK = "_NB_LINE"; //$NON-NLS-1$

    private static final long LIVENESS_CHECK_MILLIS = 1000L;

    private final int maxThreads;

    private final Object lock = new Object();

    /** All the started workers, guarded by lock. */
    private final List<ParallelThread> threads = new ArrayList<ParallelThread>();

    /** Workers waiting for a buffer, guarded by lock. */
    private final LinkedList<ParallelThread> idle = new LinkedList<ParallelThread>();

    private final TalendThreadResult threadResult = new TalendThreadResult();

    private volatile boolean stopped;

    private volatile ParallelThread errorThread;

    private volatile Exception error;

    public ParallelThreadPool(int numberOfThreads) {
        this.maxThreads = Math.max(1, numberOfThreads);
    }

    /** @return true when no other worker can be started: the next buffer goes to {@link #getFreeThread()}. */
    public boolean isFull() {
        synchronized (lock) {
            return threads.size() >= maxThreads;
        }
    }

    /** @return the number of started workers */
    public int getThreadCount() {
        synchronized (lock) {
            return threads.size();
        }
    }

    /** Starts a new worker, which already holds its first buffer. */
    public void execThread(ParallelThread thread) {
        synchronized (lock) {
            thread.pool = this;
            threads.add(thread);
            thread.setName(thread.getName() + "-parallel-" + threads.size()); //$NON-NLS-1$
        }
        // an Error is not caught by the generated code of the worker: the main flow must not wait for it forever
        thread.setUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {

            public void uncaughtException(Thread t, Throwable e) {
                setErrorThread((ParallelThread) t, e instanceof Exception ? (Exception) e : new RuntimeException(e));
                stopAllThreads();
            }
        });
        if (stopped) {
            thread.abort();
        }
        thread.start();
    }

    /**
     * Waits for a worker which has finished its buffer.
     *
     * @return a worker ready to receive a buffer, or null when the pool is stopped
     */
    public ParallelThread getFreeThread() throws InterruptedException {
        synchronized (lock) {
            try {
                while (idle.isEmpty() && !stopped) {
                    lock.wait(LIVENESS_CHECK_MILLIS);
                    if (idle.isEmpty() && !stopped) {
                        failIfAllWorkersAreDead();
                    }
                }
            } catch (InterruptedException e) {
                setErrorThread(null, e);
                stopAllThreads();
                throw e;
            }
            return stopped ? null : idle.removeFirst();
        }
    }

    private void failIfAllWorkersAreDead() {
        for (ParallelThread thread : threads) {
            if (thread.isAlive()) {
                return;
            }
        }
        setErrorThread(null, new IllegalStateException("The threads of the parallel execution are terminated")); //$NON-NLS-1$
        stopAllThreads();
    }

    /** Called by a worker which has finished its buffer. */
    void release(ParallelThread thread) {
        synchronized (lock) {
            if (!stopped) {
                idle.add(thread);
            }
            lock.notifyAll();
        }
    }

    /**
     * Called by the main flow when it has no more rows: lets the workers finish the buffers already handed over and
     * waits for their end.
     */
    public void waitForEndOfQueue() throws InterruptedException {
        for (ParallelThread thread : startedThreads()) {
            thread.endOfBuffers();
        }
        for (ParallelThread thread : startedThreads()) {
            thread.join();
        }
    }

    /**
     * Waits for the end of the workers of a stopped pool.
     *
     * @return true when all the workers are terminated
     */
    public boolean awaitTermination(long timeoutMillis) {
        long end = System.currentTimeMillis() + timeoutMillis;
        boolean interrupted = false;
        boolean terminated = true;
        for (ParallelThread thread : startedThreads()) {
            if (thread == Thread.currentThread()) {
                continue;
            }
            long remaining = end - System.currentTimeMillis();
            if (remaining > 0 && !interrupted) {
                try {
                    thread.join(remaining);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            terminated &= !thread.isAlive();
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return terminated;
    }

    /** Stops the pool: the workers end as soon as possible, the buffers not started yet are dropped. */
    public void stopAllThreads() {
        synchronized (lock) {
            stopped = true;
            idle.clear();
            lock.notifyAll();
        }
        for (ParallelThread thread : startedThreads()) {
            thread.abort();
        }
    }

    public boolean isStopped() {
        return stopped;
    }

    /**
     * Reports to the job globalMap the values written by the terminated workers: the row counters of the workers are
     * added up, for any other key the last worker wins.
     */
    public void mergeGlobalMaps() {
        for (ParallelThread thread : startedThreads()) {
            if (!thread.isAlive()) {
                thread.getLocalGlobalMap().mergeIntoParent();
            }
        }
    }

    /** Called by the main flow: fails with the first failure of the pool, if any. */
    public void checkError() throws Exception {
        Exception failure = error;
        if (failure != null) {
            throw failure;
        }
        if (stopped) {
            throw new IllegalStateException("Parallel execution stopped"); //$NON-NLS-1$
        }
    }

    /**
     * Removes the row counters of a component from the job globalMap, so that an execution does not add its rows to
     * the ones of a previous execution of the same flow.
     */
    public static void resetCounters(Map<String, Object> globalMap, String componentName) {
        String prefix = componentName + COUNTER_MARK;
        synchronized (globalMap) {
            List<String> keys = new ArrayList<String>();
            for (String key : globalMap.keySet()) {
                if (key.startsWith(prefix)) {
                    keys.add(key);
                }
            }
            for (String key : keys) {
                globalMap.remove(key);
            }
        }
    }

    private List<ParallelThread> startedThreads() {
        synchronized (lock) {
            return new ArrayList<ParallelThread>(threads);
        }
    }

    public ParallelThread getErrorThread() {
        return errorThread;
    }

    /** @return the first failure of the pool, or null */
    public Exception getError() {
        return error;
    }

    /**
     * Only the first failure is kept. The failures which follow the stop of the pool are its consequences: they are
     * not kept either.
     */
    public void setErrorThread(ParallelThread thread, Exception exception) {
        synchronized (lock) {
            if (error == null && !stopped) {
                errorThread = thread;
                error = exception;
            }
        }
    }

    public TalendThreadResult getTalendThreadResult() {
        return threadResult;
    }
}
