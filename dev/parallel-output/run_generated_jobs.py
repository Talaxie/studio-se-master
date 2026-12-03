#!/usr/bin/env python3
"""Run the jobs of create_test_jobs.py once a Talaxie Studio or TOS_CLI_GEN has generated their code.

The code generation compiles the jobs in the workspace; this script only runs the compiled classes and checks their
verdict. --libs lists the folders where the libraries of the jobs are looked for (HSQLDB, log4j, ...), such as the
`lib` folder of a built job and the local Maven repository.
"""

import argparse
import os
from pathlib import Path
import subprocess

PROJECT = "PARALLEL_OUTPUT_TEST"
LIBRARIES = ["hsqldb-2.7.1.jar", "talend_file_enhanced-1.3.jar", "log4j-api-*.jar", "log4j-core-*.jar",
             "log4j-1.2-api-*.jar", "log4j-slf4j-impl-*.jar", "slf4j-api-*.jar", "dom4j-*.jar", "crypto-utils-*.jar",
             "commons-collections-3*.jar"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspace", required=True, type=Path)
    parser.add_argument("--libs", required=True, type=Path, nargs="+")
    args = parser.parse_args()
    poms = args.workspace.resolve() / PROJECT / "poms"
    jars = []
    for pattern in LIBRARIES:
        found = sorted(p for folder in args.libs for p in folder.resolve().rglob(pattern))
        if not found:
            raise SystemExit("Library not found in --libs: " + pattern)
        jars.append(found[-1])

    def run(job):
        classes = poms / "jobs/process" / (job.lower() + "_0.1") / "target/classes"
        if not classes.is_dir():
            raise SystemExit("Generate the code of " + job + " first: " + str(classes) + " is missing")
        classpath = os.pathsep.join(map(str, [classes, poms / "code/routines/target/classes", *jars]))
        main_class = "%s.%s_0_1.%s" % (PROJECT.lower(), job.lower(), job)
        return subprocess.run(["java", "-cp", classpath, main_class, "--context=Default"], capture_output=True,
                              text=True, timeout=300)

    nominal = run("TEST_PARALLEL_OUTPUT")
    print(nominal.stdout.strip())
    if nominal.returncode != 0 or "PARALLEL OUTPUT TEST OK" not in nominal.stdout:
        raise SystemExit("TEST_PARALLEL_OUTPUT failed (exit %d):\n%s" % (nominal.returncode, nominal.stderr))

    failure = run("TEST_PARALLEL_OUTPUT_FAILURE")
    handled = run("TEST_PARALLEL_OUTPUT_HANDLED")
    sequential = run("TEST_SEQUENTIAL_HANDLED")
    print(handled.stdout.strip())
    marker = "PARALLEL OUTPUT ERROR HANDLER: "
    checks = {"without error branch, the job fails": failure.returncode != 0,
              "the failure is the one of the parallelized component":
                  "Exception in component tDBOutput_1" in failure.stderr
                  and "Exception in component tDBOutput_1" in handled.stderr,
              "the error branch runs with the error message of the component":
                  marker in handled.stdout and marker + "null" not in handled.stdout,
              "with an error branch, same exit code as the sequential job":
                  marker in sequential.stdout and handled.returncode == sequential.returncode}
    failed = [name for name, ok in checks.items() if not ok]
    if failed:
        raise SystemExit("Failure jobs: %s (exit codes %d, %d, sequential %d)" % (
            failed, failure.returncode, handled.returncode, sequential.returncode) + os.linesep + handled.stderr)
    print("PASS: generated jobs (nominal, failure of a thread with and without error branch)")


if __name__ == "__main__":
    main()
