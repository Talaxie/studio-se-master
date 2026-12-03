import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Frame of a generated job around the emitted tAsyncOut / tAsyncIn fragments: the members a job has, and a fake
 * parallelized component "tDBOutput_1" which records what the threads write.
 */
public abstract class ParallelPipelineSupport {

    /** Stands for routines.system.Dynamic: the emitted code must hand a copy of it over to the threads. */
    public static class Extra {

        public final List<Object> values = new ArrayList<Object>();

        public static final AtomicInteger COPIES = new AtomicInteger();

        public Extra copy() {
            COPIES.incrementAndGet();
            Extra copy = new Extra();
            copy.values.addAll(values);
            return copy;
        }
    }

    public static class row1Struct {

        public Integer ID;

        public String LABEL;

        public Extra EXTRA;
    }

    public static class pRow_row1Struct {

        public Integer ID;

        public String LABEL;

        public Extra EXTRA;
    }

    public static class Context {

        public String unitSize = "100";
    }

    public class TalendException extends Exception {

        private static final long serialVersionUID = 1L;

        private final Exception e;

        private final String currentComponent;

        public TalendException(Exception e, String currentComponent) {
            this.e = e;
            this.currentComponent = currentComponent;
        }

        public Exception getException() {
            return e;
        }

        public String getCurrentComponent() {
            return currentComponent;
        }
    }

    public class Log {

        public final List<String> fatal = Collections.synchronizedList(new ArrayList<String>());

        public void fatal(String message, Throwable cause) {
            fatal.add(message);
        }
    }

    protected final Context context = new Context();

    protected final Log log = new Log();

    protected Map<String, Object> globalMap;

    // what the fake component has written
    protected Set<Integer> written;

    protected Set<String> threads;

    protected AtomicInteger commits;

    protected AtomicInteger uncommittedAtEnd;

    protected AtomicInteger componentRuns;

    /** Row at which the fake component fails, 0 for none. */
    protected volatile int componentFailsAt;

    /** Row at which the main flow fails, 0 for none. */
    protected volatile int flowFailsAt;

    protected abstract void mainFlow(int rows) throws Exception;

    /** Called by a thread for each row, where a database output executes its statement. */
    protected void write(pRow_row1Struct row) throws Exception {
        if (componentFailsAt != 0 && row.ID.intValue() == componentFailsAt) {
            throw new java.sql.SQLException("duplicate key " + row.ID);
        }
        if (!("row " + row.ID).equals(row.LABEL) || row.EXTRA == null || !row.EXTRA.values.contains(row.ID)) {
            throw new AssertionError("Row mixed up between threads: " + row.ID + " / " + row.LABEL);
        }
        if (!written.add(row.ID)) {
            throw new AssertionError("Row written twice: " + row.ID);
        }
        threads.add(Thread.currentThread().getName());
    }

    private void reset(String unitSize) {
        context.unitSize = unitSize;
        globalMap = Collections.synchronizedMap(new HashMap<String, Object>());
        written = Collections.synchronizedSet(new HashSet<Integer>());
        threads = Collections.synchronizedSet(new HashSet<String>());
        commits = new AtomicInteger();
        uncommittedAtEnd = new AtomicInteger();
        componentRuns = new AtomicInteger();
        componentFailsAt = 0;
        flowFailsAt = 0;
        log.fatal.clear();
        Extra.COPIES.set(0);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private void checkNoPoolLeftInTheGlobalMap() {
        for (String key : new ArrayList<String>(globalMap.keySet())) {
            check(!key.startsWith("PARALLEL_FLOW_"), "Left in the globalMap: " + key);
        }
    }

    protected void test(String variant) throws Exception {
        boolean keepEmpty = "keepEmpty".equals(variant);

        // every row once, one commit per buffer, counters added up
        reset(" 100 ");
        globalMap.put("tDBOutput_1_NB_LINE", 5); // previous execution of the flow
        mainFlow(1037);
        check(written.size() == 1037, "Rows written: " + written.size());
        check(threads.size() == 2, "Threads: " + threads);
        check(componentRuns.get() == 2, "Component runs: " + componentRuns);
        check(commits.get() == 11 && uncommittedAtEnd.get() == 0,
                "Commits: " + commits + ", rows left to the end of the component: " + uncommittedAtEnd);
        check(Integer.valueOf(1037).equals(globalMap.get("tDBOutput_1_NB_LINE")), "NB_LINE: " + globalMap.get("tDBOutput_1_NB_LINE"));
        check(Integer.valueOf(1037).equals(globalMap.get("tAsyncOut_tDBOutput_1_NB_LINE")), "tAsyncOut NB_LINE");
        check(Integer.valueOf(1037).equals(globalMap.get("tAsyncIn_tDBOutput_1_NB_LINE")), "tAsyncIn NB_LINE");
        check(Extra.COPIES.get() == 1037, "Dynamic copies: " + Extra.COPIES);
        checkNoPoolLeftInTheGlobalMap();

        // fewer rows than a buffer: a single thread
        reset("100");
        mainFlow(7);
        check(written.size() == 7 && threads.size() == 1 && commits.get() == 1, "Small flow: " + written.size() + " rows, "
                + threads.size() + " thread(s), " + commits + " commit(s)");

        // no row: the component only runs when asked to
        reset("100");
        mainFlow(0);
        check(componentRuns.get() == (keepEmpty ? 1 : 0), "Component runs without rows: " + componentRuns);
        check(keepEmpty ? Integer.valueOf(0).equals(globalMap.get("tDBOutput_1_NB_LINE"))
                : !globalMap.containsKey("tDBOutput_1_NB_LINE"), "NB_LINE without rows: " + globalMap.get("tDBOutput_1_NB_LINE"));

        // failure of the component in a thread: the flow fails with it and stops
        reset("100");
        componentFailsAt = 450;
        try {
            mainFlow(100000);
            throw new AssertionError("The failure of a thread must fail the flow");
        } catch (TalendException e) {
            check("tDBOutput_1".equals(e.getCurrentComponent()) && e.getException().getMessage().equals("duplicate key 450"),
                    "Reported failure: " + e.getCurrentComponent() + " " + e.getException());
        }
        check(written.size() < 100000, "The flow went on after the failure");
        check("log4j".equals(variant) ? log.fatal.equals(Collections.singletonList("tDBOutput_1 duplicate key 450"))
                : log.fatal.isEmpty(), "Fatal log: " + log.fatal);
        checkNoPoolLeftInTheGlobalMap();
        int writtenAfterFailure = written.size();
        Thread.sleep(200);
        check(written.size() == writtenAfterFailure, "A thread is still writing after the failure of the flow");

        // failure of the main flow: the threads stop, and their stop is not reported as a failure of the component
        reset("100");
        flowFailsAt = 450;
        try {
            mainFlow(100000);
            throw new AssertionError("The failure of the flow must be thrown");
        } catch (IllegalStateException e) {
            check("flow failure".equals(e.getMessage()), "Flow failure: " + e);
        }
        check(log.fatal.isEmpty(), "Fatal log for the stop of the threads: " + log.fatal);
        writtenAfterFailure = written.size();
        Thread.sleep(200);
        check(written.size() == writtenAfterFailure && written.size() <= 450, "Rows written: " + written.size());
        checkNoPoolLeftInTheGlobalMap();

        System.out.println("PASS generated parallel pipeline: " + variant);
    }
}
