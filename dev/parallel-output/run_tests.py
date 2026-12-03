#!/usr/bin/env python3
"""Focused regressions for the parallel execution of output components (tAsyncOut / tAsyncIn).

Runs the unit tests of the runtime classes, compiles the real JET emitters of the two technical components, then
compiles and runs the code they emit. The supplied Talaxie plugins directory is only read; all generated files go to
--output. Requires JDK 21 on the PATH, and JUnit 4.13.2 in the local Maven repository.
"""

import argparse
import os
from pathlib import Path
import re
import subprocess

VARIANTS = ["default", "keepEmpty", "log4j"]

PIPELINE = """import java.util.*;
import routines.system.ParallelThread;
import routines.system.ParallelThreadPool;

public class %(name)s extends ParallelPipelineSupport {

    protected void mainFlow(int rows) throws Exception {
        Map<String, Object> resourceMap = new HashMap<String, Object>();
        // like a job, the flow reuses the same row object for all the rows
        row1Struct row1 = new row1Struct();
        try {
%(out_begin)s
            for (int i = 1; i <= rows; i++) {
                if (i == flowFailsAt) {
                    throw new IllegalStateException("flow failure");
                }
                row1.ID = i;
                row1.LABEL = "row " + i;
                row1.EXTRA = new Extra();
                row1.EXTRA.values.add(i);
%(out_main)s
            }
%(out_end)s
        } finally {
%(out_finally)s
        }
    }

    // same shape as the parallelized branch of subprocess_header.javajet / subprocess_footer.javajet
    public void tAsyncIn_tDBOutput_1Process(final Map<String, Object> globalMap) throws TalendException {
        try {
            final ParallelThreadPool pool = (ParallelThreadPool) globalMap.get("PARALLEL_FLOW_POOL_tAsyncOut_tDBOutput_1");
            class tAsyncIn_tDBOutput_1_ParallelThread extends ParallelThread {

                public tAsyncIn_tDBOutput_1_ParallelThread(Map<String, Object> globalMap, Object[] lockWrite) {
                    super(globalMap, lockWrite);
                }

                public void run() {
                    String currentComponent = "tDBOutput_1";
                    try {
                        pRow_row1Struct pRow_row1 = new pRow_row1Struct();
                        // [tDBOutput_1 begin]
                        componentRuns.incrementAndGet();
                        int nb_line_tDBOutput_1 = 0;
                        int commitEvery_tDBOutput_1 = 10000;
                        int commitCounter_tDBOutput_1 = 0;
%(in_begin)s
                        // [tDBOutput_1 main], as the database outputs do when they are parallelized
                        commitEvery_tDBOutput_1 = buffersSize_tAsyncIn_tDBOutput_1;
                        write(pRow_row1);
                        nb_line_tDBOutput_1++;
                        commitCounter_tDBOutput_1++;
                        if (commitEvery_tDBOutput_1 <= commitCounter_tDBOutput_1) {
                            commits.incrementAndGet();
                            commitCounter_tDBOutput_1 = 0;
                        }
%(in_end)s
                        // [tDBOutput_1 end], as DBOutputEndGlobalVars.javajet
                        uncommittedAtEnd.addAndGet(commitCounter_tDBOutput_1);
                        if (globalMap.get("tDBOutput_1_NB_LINE") == null) {
                            globalMap.put("tDBOutput_1_NB_LINE", nb_line_tDBOutput_1);
                        } else {
                            globalMap.put("tDBOutput_1_NB_LINE", (Integer) globalMap.get("tDBOutput_1_NB_LINE") + nb_line_tDBOutput_1);
                        }
                    } catch (java.lang.Exception e) {
                        this.status = "failure";
                        pool.setErrorThread(this, new TalendException(e, currentComponent));
                        pool.stopAllThreads();
                    }
                }
            }

            List<String[]> buffer = (List<String[]>) globalMap.get("PARALLEL_FLOW_BUFFER_tAsyncOut_tDBOutput_1");
            if (pool.isFull()) {
                ParallelThread pt = pool.getFreeThread();
                if (pt != null) {
                    pt.putBuffer(buffer);
                }
            } else {
                tAsyncIn_tDBOutput_1_ParallelThread pt = new tAsyncIn_tDBOutput_1_ParallelThread(globalMap,
                        (Object[]) globalMap.get("PARALLEL_FLOW_LOCK_tAsyncOut_tDBOutput_1"));
                pt.putBuffer(buffer);
                pool.execThread(pt);
            }
        } catch (InterruptedException e) {
            e.printStackTrace();
        } catch (java.lang.Exception te) {
            throw new TalendException(te, "tAsyncIn_tDBOutput_1");
        }
    }

    public static void main(String[] args) throws Exception {
        new %(name)s().test("%(variant)s");
    }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--plugins", required=True, type=Path, help="plugins directory of a Talaxie Studio")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    here = Path(__file__).resolve().parent
    root = here.parents[1]
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    plugins = args.plugins.resolve()

    def run(*command):
        subprocess.run([str(c) for c in command], check=True)

    def classpath_file(name, entries):
        # too long for a Windows command line: javac and java both read argument files
        path = out / name
        path.write_text('-cp\n"' + os.pathsep.join(Path(e).as_posix() for e in entries) + '"\n', encoding="utf-8")
        return "@" + str(path)

    # 1. runtime classes: Java 8 API (the jobs may run on an older JVM than the Studio) and unit tests
    system = root / "tcommon-studio-se/main/plugins/org.talend.librariesmanager/resources/java/routines/system"
    runtime = out / "runtime"
    runtime.mkdir(exist_ok=True)
    run("javac", "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-d", runtime,
        *(system / name for name in ["ParallelThread.java", "ParallelThreadPool.java", "TalendThreadResult.java"]))
    maven = Path.home() / ".m2/repository"
    junit = classpath_file("junit.cp", [runtime, maven / "junit/junit/4.13.2/junit-4.13.2.jar",
                                        maven / "org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar"])
    run("javac", "-encoding", "UTF-8", junit, "-d", runtime, root
        / "tcommon-studio-se/test/plugins/org.talend.librariesmanager.test/src/routines/system/ParallelThreadPoolTest.java")
    run("java", junit, "org.junit.runner.JUnitCore", "routines.system.ParallelThreadPoolTest")

    # 2. real JET emitters of the two components
    studio = classpath_file("studio.cp", [out, *sorted(p for p in plugins.glob("*.jar")
                                                        if not p.name.startswith("org.apache.jasper.glassfish_")),
                                           *sorted(p for p in plugins.iterdir() if p.is_dir())])
    components = root / "tdi-studio-se/main/plugins/org.talend.designer.components.localprovider/components"

    def flatten(path):
        return re.sub(r'<%@\s*include\s+file="([^"]+)"\s*%>', lambda m: flatten(path.parent / m[1]),
                      path.read_text(encoding="utf-8"))

    emitters = []
    arguments = []
    for component, parts in [("Out", ["begin", "main", "end", "finally"]), ("In", ["begin", "end"])]:
        for part in parts:
            name = "Parallel" + component + part
            flat = out / (name + ".javajet")
            flat.write_text(flatten(components / ("tAsync" + component) / ("tAsync%s_%s.javajet" % (component, part))),
                            encoding="utf-8")
            emitters.append(out / (name + ".java"))
            arguments += [flat, emitters[-1]]
    run("javac", "-proc:none", "-encoding", "UTF-8", studio, "-d", out, here / "CompileTemplates.java")
    run("java", studio, "CompileTemplates", *arguments)
    run("javac", "-proc:none", "-nowarn", "-encoding", "UTF-8", studio, "-d", out, *emitters, here / "GenerateParallel.java")
    run("java", studio, "GenerateParallel", out)

    # 3. compile and run the emitted code in the frame of a job
    pipelines = out / "pipelines"
    pipelines.mkdir(exist_ok=True)
    sources = [here / "ParallelPipelineSupport.java"]
    for variant in VARIANTS:
        name = "GeneratedParallel_" + variant
        fragments = {key: (out / ("%s-%s.fragment" % (key.replace("_", "-"), variant))).read_text(encoding="utf-8")
                     for key in ["out_begin", "out_main", "out_end", "out_finally", "in_begin", "in_end"]}
        sources.append(pipelines / (name + ".java"))
        sources[-1].write_text(PIPELINE % dict(fragments, name=name, variant=variant), encoding="utf-8")
    jobs = classpath_file("jobs.cp", [pipelines, runtime])
    run("javac", "--release", "8", "-Xlint:-options", "-nowarn", "-encoding", "UTF-8", jobs, "-d", pipelines, *sources)
    for variant in VARIANTS:
        run("java", jobs, "GeneratedParallel_" + variant)
    print("PASS: runtime unit tests, %d JET emitters, %d generated pipelines" % (len(emitters), len(VARIANTS)))


if __name__ == "__main__":
    main()
