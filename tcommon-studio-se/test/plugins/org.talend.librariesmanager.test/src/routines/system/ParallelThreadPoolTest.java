package routines.system;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

/**
 * Drives the pool the way the generated code does: the main flow as in the parallelized branch of
 * subprocess_footer.javajet, the workers as in tAsyncIn_begin.javajet.
 */
public class ParallelThreadPoolTest {

    private static final long TIMEOUT = 20000L;

    /** What the generated code of the parallelized component does in a worker. */
    interface Body {

        void run(Worker worker) throws Exception;
    }

    static class Worker extends ParallelThread {

        private final ParallelThreadPool owner;

        private final Body body;

        Worker(Map<String, Object> globalMap, ParallelThreadPool owner, Body body) {
            super(globalMap, new Object[0]);
            this.owner = owner;
            this.body = body;
        }

        Map<String, Object> map() {
            return globalMap;
        }

        @Override
        public void run() {
            try {
                body.run(this);
            } catch (Exception e) {
                status = "failure";
                owner.setErrorThread(this, e);
                owner.stopAllThreads();
            }
        }
    }

    /** Main flow side: hands a buffer over to a new worker, or to the first free one. */
    private static Worker dispatch(ParallelThreadPool pool, Map<String, Object> globalMap, List<?> buffer, Body body)
            throws InterruptedException {
        if (pool.isFull()) {
            ParallelThread free = pool.getFreeThread();
            if (free != null) {
                free.putBuffer(buffer);
            }
            return (Worker) free;
        }
        Worker worker = new Worker(globalMap, pool, body);
        worker.putBuffer(buffer);
        pool.execThread(worker);
        return worker;
    }

    private static List<Integer> rows(int from, int count) {
        List<Integer> rows = new ArrayList<Integer>();
        for (int i = 0; i < count; i++) {
            rows.add(from + i);
        }
        return rows;
    }

    /** Counts the rows like DBOutputEndGlobalVars.javajet does for a parallelized component. */
    private static Body countingBody(final String component, final Set<Integer> seen, final AtomicInteger batches) {
        return new Body() {

            public void run(Worker worker) throws Exception {
                int nbLine = 0;
                List<?> buffer;
                while ((buffer = worker.takeBuffer()) != null) {
                    for (Object row : buffer) {
                        worker.checkStopped();
                        assertTrue("row processed twice: " + row, seen.add((Integer) row));
                        nbLine++;
                    }
                    batches.incrementAndGet();
                }
                Map<String, Object> globalMap = worker.map();
                if (globalMap.get(component + "_NB_LINE") == null) {
                    globalMap.put(component + "_NB_LINE", nbLine);
                } else {
                    globalMap.put(component + "_NB_LINE", (Integer) globalMap.get(component + "_NB_LINE") + nbLine);
                }
                globalMap.put(component + "_LAST_THREAD", Thread.currentThread().getName());
            }
        };
    }

    @Test(timeout = TIMEOUT)
    public void everyRowIsProcessedOnceAndTheCountersAreAddedUp() throws Exception {
        Map<String, Object> globalMap = new HashMap<String, Object>();
        globalMap.put("tDBOutput_2_NB_LINE", 999); // previous execution of the same flow
        globalMap.put("tDBOutput_20_NB_LINE", 7); // another component
        ParallelThreadPool.resetCounters(globalMap, "tDBOutput_2");
        assertFalse(globalMap.containsKey("tDBOutput_2_NB_LINE"));

        ParallelThreadPool pool = new ParallelThreadPool(3);
        Set<Integer> seen = Collections.synchronizedSet(new HashSet<Integer>());
        AtomicInteger batches = new AtomicInteger();
        Set<Worker> workers = new HashSet<Worker>();
        for (int i = 0; i < 40; i++) {
            workers.add(dispatch(pool, globalMap, rows(i * 250, 250), countingBody("tDBOutput_2", seen, batches)));
            pool.checkError();
        }
        workers.add(dispatch(pool, globalMap, rows(10000, 17), countingBody("tDBOutput_2", seen, batches)));
        assertEquals(3, pool.getThreadCount());
        assertEquals(3, workers.size());
        assertFalse("the counters stay in the workers until the merge", globalMap.containsKey("tDBOutput_2_NB_LINE"));

        pool.waitForEndOfQueue();
        pool.mergeGlobalMaps();
        pool.checkError();

        assertEquals(10017, seen.size());
        assertEquals(41, batches.get());
        assertEquals(Integer.valueOf(10017), globalMap.get("tDBOutput_2_NB_LINE"));
        assertEquals(Integer.valueOf(7), globalMap.get("tDBOutput_20_NB_LINE"));
        assertTrue(String.valueOf(globalMap.get("tDBOutput_2_LAST_THREAD")).contains("-parallel-"));
        for (Worker worker : workers) {
            assertFalse(worker.isAlive());
            assertEquals("", worker.status);
        }
    }

    @Test(timeout = TIMEOUT)
    public void theMainFlowWaitsForAFreeWorker() throws Exception {
        final Map<String, Object> globalMap = new HashMap<String, Object>();
        final ParallelThreadPool pool = new ParallelThreadPool(1);
        final CountDownLatch firstBufferStarted = new CountDownLatch(1);
        final CountDownLatch releaseFirstBuffer = new CountDownLatch(1);
        final List<Object> processed = Collections.synchronizedList(new ArrayList<Object>());
        final Body body = new Body() {

            public void run(Worker worker) throws Exception {
                List<?> buffer;
                while ((buffer = worker.takeBuffer()) != null) {
                    firstBufferStarted.countDown();
                    assertTrue(releaseFirstBuffer.await(TIMEOUT, TimeUnit.MILLISECONDS));
                    processed.addAll(buffer);
                }
            }
        };
        dispatch(pool, globalMap, Arrays.asList(1, 2), body);
        assertTrue(firstBufferStarted.await(TIMEOUT, TimeUnit.MILLISECONDS));
        assertTrue(pool.isFull());

        final CountDownLatch secondBufferHandedOver = new CountDownLatch(1);
        Thread mainFlow = new Thread() {

            @Override
            public void run() {
                try {
                    dispatch(pool, globalMap, Arrays.asList(3), body);
                    secondBufferHandedOver.countDown();
                } catch (InterruptedException e) {
                    // the test fails on the latch
                }
            }
        };
        mainFlow.start();
        assertFalse("handed over while the only worker is busy", secondBufferHandedOver.await(300, TimeUnit.MILLISECONDS));
        releaseFirstBuffer.countDown();
        assertTrue(secondBufferHandedOver.await(TIMEOUT, TimeUnit.MILLISECONDS));
        pool.waitForEndOfQueue();
        assertEquals(Arrays.<Object> asList(1, 2, 3), processed);
        assertEquals(1, pool.getThreadCount());
    }

    @Test(timeout = TIMEOUT)
    public void aWorkerWritesToItsOwnMapUntilTheMerge() throws Exception {
        Map<String, Object> globalMap = Collections.synchronizedMap(new HashMap<String, Object>());
        globalMap.put("conn_tDBConnection_1", "shared");
        globalMap.put("toRemove", "x");
        ParallelThreadPool pool = new ParallelThreadPool(2);
        globalMap.put(ParallelThreadPool.KEY_PREFIX + "BUFFER_tAsyncOut_1", "buffer of the main flow");
        final CountDownLatch written = new CountDownLatch(1);
        final CountDownLatch goOn = new CountDownLatch(1);
        Worker worker = dispatch(pool, globalMap, Arrays.asList(1), new Body() {

            public void run(Worker w) throws Exception {
                while (w.takeBuffer() != null) {
                    assertEquals("shared", w.map().get("conn_tDBConnection_1"));
                    assertFalse(w.map().containsKey(ParallelThreadPool.KEY_PREFIX + "BUFFER_tAsyncOut_1"));
                    w.map().put("tDBOutput_1_ERROR_MESSAGE", "from the worker");
                    w.map().put("tDBOutput_1_NB_LINE_INSERTED", 5L);
                    w.map().remove("toRemove");
                    written.countDown();
                    assertTrue(goOn.await(TIMEOUT, TimeUnit.MILLISECONDS));
                }
            }
        });
        assertTrue(written.await(TIMEOUT, TimeUnit.MILLISECONDS));
        assertNull(globalMap.get("tDBOutput_1_ERROR_MESSAGE"));
        assertEquals("x", globalMap.get("toRemove"));
        pool.mergeGlobalMaps(); // the worker is still running: nothing to report yet
        assertNull(globalMap.get("tDBOutput_1_ERROR_MESSAGE"));

        goOn.countDown();
        pool.waitForEndOfQueue();
        pool.mergeGlobalMaps();
        pool.mergeGlobalMaps();
        assertEquals("from the worker", globalMap.get("tDBOutput_1_ERROR_MESSAGE"));
        assertEquals(Long.valueOf(5), globalMap.get("tDBOutput_1_NB_LINE_INSERTED"));
        assertFalse(globalMap.containsKey("toRemove"));

        // the error handling code may still hold the map of the worker: it now relays to the job map
        globalMap.put("fromTheJob", 1);
        assertEquals(1, worker.map().get("fromTheJob"));
        worker.map().put("fromTheHandler", 2);
        assertEquals(2, globalMap.get("fromTheHandler"));
        worker.map().remove("fromTheJob");
        assertFalse(globalMap.containsKey("fromTheJob"));
    }

    @Test(timeout = TIMEOUT)
    public void theFailureOfAWorkerStopsThePoolAndReachesTheMainFlow() throws Exception {
        Map<String, Object> globalMap = new HashMap<String, Object>();
        final ParallelThreadPool pool = new ParallelThreadPool(2);
        final CountDownLatch healthyWorkerBusy = new CountDownLatch(1);
        final CountDownLatch failed = new CountDownLatch(1);
        final AtomicInteger rowsAfterStop = new AtomicInteger();
        final IllegalArgumentException failure = new IllegalArgumentException("duplicate key");
        Worker healthy = dispatch(pool, globalMap, rows(0, 1000000), new Body() {

            public void run(Worker worker) throws Exception {
                List<?> buffer;
                while ((buffer = worker.takeBuffer()) != null) {
                    healthyWorkerBusy.countDown();
                    assertTrue(failed.await(TIMEOUT, TimeUnit.MILLISECONDS));
                    for (Object row : buffer) {
                        worker.checkStopped();
                        rowsAfterStop.incrementAndGet();
                    }
                }
            }
        });
        assertTrue(healthyWorkerBusy.await(TIMEOUT, TimeUnit.MILLISECONDS));
        Worker failing = dispatch(pool, globalMap, rows(0, 10), new Body() {

            public void run(Worker worker) throws Exception {
                worker.takeBuffer();
                throw failure;
            }
        });
        failing.join(TIMEOUT);
        assertTrue(pool.isStopped());
        failed.countDown();

        assertNull("no free worker in a stopped pool", dispatch(pool, globalMap, rows(0, 10), null));
        try {
            pool.checkError();
            fail("the main flow must get the failure");
        } catch (IllegalArgumentException e) {
            assertSame(failure, e);
        }
        assertSame(failing, pool.getErrorThread());
        assertTrue(pool.awaitTermination(TIMEOUT));
        assertEquals("the other worker stops writing", 0, rowsAfterStop.get());
        assertEquals("failure", healthy.status);
        assertSame("only the first failure is kept", failure, pool.getError());
    }

    @Test(timeout = TIMEOUT)
    public void anErrorInAWorkerDoesNotBlockTheMainFlow() throws Exception {
        Map<String, Object> globalMap = new HashMap<String, Object>();
        ParallelThreadPool pool = new ParallelThreadPool(1);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        try {
            dispatch(pool, globalMap, rows(0, 10), new Body() {

                public void run(Worker worker) throws Exception {
                    worker.takeBuffer();
                    throw new OutOfMemoryError("simulated");
                }
            });
            assertNull(dispatch(pool, globalMap, rows(0, 10), null));
            assertTrue(pool.isStopped());
            assertTrue(pool.getError().getCause() instanceof OutOfMemoryError);
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }

    @Test(timeout = TIMEOUT)
    public void theFailureOfTheMainFlowStopsTheWorkersWithoutBeingReportedAsTheirs() throws Exception {
        Map<String, Object> globalMap = new HashMap<String, Object>();
        ParallelThreadPool pool = new ParallelThreadPool(2);
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch stopRequested = new CountDownLatch(1);
        final AtomicInteger buffers = new AtomicInteger();
        Body body = new Body() {

            public void run(Worker worker) throws Exception {
                List<?> buffer;
                while ((buffer = worker.takeBuffer()) != null) {
                    buffers.incrementAndGet();
                    started.countDown();
                    assertTrue(stopRequested.await(TIMEOUT, TimeUnit.MILLISECONDS));
                    for (Object row : buffer) {
                        worker.checkStopped();
                    }
                }
            }
        };
        Worker worker = dispatch(pool, globalMap, rows(0, 10), body);
        assertTrue(started.await(TIMEOUT, TimeUnit.MILLISECONDS));
        // what tAsyncOut_finally.javajet does when the flow has failed
        pool.stopAllThreads();
        stopRequested.countDown();
        assertTrue(pool.awaitTermination(TIMEOUT));
        pool.mergeGlobalMaps();
        assertEquals("failure", worker.status);
        assertNull("the stop of a worker is a consequence, not a failure to report", pool.getError());
        worker.putBuffer(rows(0, 10));
        assertEquals(1, buffers.get());
    }

    @Test(timeout = TIMEOUT)
    public void anEmptyBufferRunsTheComponentOnce() throws Exception {
        Map<String, Object> globalMap = new HashMap<String, Object>();
        ParallelThreadPool pool = new ParallelThreadPool(4);
        assertEquals(0, pool.getThreadCount());
        Set<Integer> seen = Collections.synchronizedSet(new HashSet<Integer>());
        AtomicInteger batches = new AtomicInteger();
        dispatch(pool, globalMap, new ArrayList<Integer>(), countingBody("tDBOutput_1", seen, batches));
        pool.waitForEndOfQueue();
        pool.mergeGlobalMaps();
        pool.checkError();
        assertEquals(1, batches.get());
        assertEquals(Integer.valueOf(0), globalMap.get("tDBOutput_1_NB_LINE"));
    }

    @Test(timeout = TIMEOUT)
    public void anInterruptedMainFlowDoesNotLoseItsBufferSilently() throws Exception {
        final Map<String, Object> globalMap = new HashMap<String, Object>();
        final ParallelThreadPool pool = new ParallelThreadPool(1);
        final CountDownLatch busy = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Body body = new Body() {

            public void run(Worker worker) throws Exception {
                while (worker.takeBuffer() != null) {
                    busy.countDown();
                    release.await(TIMEOUT, TimeUnit.MILLISECONDS);
                }
            }
        };
        dispatch(pool, globalMap, rows(0, 1), body);
        assertTrue(busy.await(TIMEOUT, TimeUnit.MILLISECONDS));
        Thread.currentThread().interrupt();
        try {
            dispatch(pool, globalMap, rows(0, 1), body);
            fail("interrupted");
        } catch (InterruptedException e) {
            // as in the generated code, which goes on: the pool keeps the failure for checkError()
        }
        release.countDown();
        try {
            pool.checkError();
            fail("the buffer was not handed over");
        } catch (InterruptedException e) {
            assertSame(e, pool.getError());
        }
        assertTrue(pool.awaitTermination(TIMEOUT));
    }
}
