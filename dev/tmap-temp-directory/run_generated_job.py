#!/usr/bin/env python3
"""Check the jobs of create_test_jobs.py once a Talaxie Studio or TOS_CLI_GEN has generated their code.

For the tMap job and for the tUniqRow job:
1. the generated source takes the temporary directory from java.io.tmpdir, not from a path of the build machine;
2. the job gives the expected rows, writes its temporary files in the java.io.tmpdir it is given and removes them.
For the tMap job, run with a java.io.tmpdir that does not exist yet: the job creates it, as it does for any temporary
directory.

--libs lists the folders where the libraries of the jobs are looked for, such as a local Maven repository.
"""

import argparse
import os
from pathlib import Path
import subprocess

PROJECT = "TMAP_TEMP_DIRECTORY_TEST"
LIBRARIES = ["advancedPersistentLookupLib-1.5.jar", "jboss-marshalling-2*.jar", "jboss-marshalling-river-2*.jar",
             "trove-1.0.2.jar", "commons-collections-3.2.2.jar", "talend_file_enhanced-1.3.jar", "log4j-api-*.jar",
             "log4j-core-*.jar", "log4j-1.2-api-*.jar", "log4j-slf4j-impl-*.jar", "slf4j-api-*.jar", "dom4j-*.jar",
             "crypto-utils-*.jar"]
TEMP_DIRECTORY = 'System.getProperty("java.io.tmpdir") + "/"'
# job, start of the generated lines that build a temporary path, number of such lines, verdict, name of the files
JOBS = [
    # one path for the lookup files, one for the main rows sorted on disk
    ("TEST_TMAP_TEMP_DIRECTORY", 'jobName +"_tMapData_"', 2, "TMAP TEMP DIRECTORY TEST OK", "_tMapData_"),
    ("TEST_TUNIQROW_TEMP_DIRECTORY", "String temp_file_path_prefix_", 1, "TUNIQROW TEMP DIRECTORY TEST OK",
     "_tUniqRow_1_"),
]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspace", required=True, type=Path)
    parser.add_argument("--libs", required=True, type=Path, nargs="+")
    parser.add_argument("--output", required=True, type=Path, help="empty working folder of the test")
    args = parser.parse_args()
    poms = args.workspace.resolve() / PROJECT / "poms"
    output = args.output.resolve()

    jars = []
    for pattern in LIBRARIES:
        found = sorted(p for folder in args.libs for p in folder.resolve().rglob(pattern))
        if not found:
            raise SystemExit("Library not found in --libs: " + pattern)
        jars.append(found[-1])

    for job, marker, count, verdict, file_marker in JOBS:
        folder = poms / "jobs/process" / (job.lower() + "_0.1")
        sources = list(folder.rglob(job + ".java"))
        if not sources:
            raise SystemExit("Generate the code of " + job + " first: nothing in " + str(folder))
        paths = [line.strip() for line in sources[0].read_text(encoding="UTF-8").splitlines() if marker in line]
        if len(paths) != count or not all(TEMP_DIRECTORY in line for line in paths):
            raise SystemExit(job + ": unexpected temporary paths in the generated code:" + os.linesep
                             + os.linesep.join(paths))
        print("PASS: %s, generated code uses java.io.tmpdir (%d paths)" % (job, len(paths)))

        classes = folder / "target/classes"
        if not any(classes.rglob(job + ".class")):
            raise SystemExit(job + " is not compiled: " + str(classes))
        classpath = os.pathsep.join(map(str, [classes, poms / "code/routines/target/classes", *jars]))
        main_class = "%s.%s_0_1.%s" % (PROJECT.lower(), job.lower(), job)

        def run(temp):
            return subprocess.run(["java", "-Djava.io.tmpdir=" + str(temp), "-cp", classpath, main_class,
                                   "--context=Default"], capture_output=True, text=True, timeout=300)

        temp = output / (job.lower() + "-temp")
        temp.mkdir(parents=True, exist_ok=True)
        nominal = run(temp)
        print(nominal.stdout.strip())
        if nominal.returncode != 0 or verdict not in nominal.stdout:
            raise SystemExit("%s failed (exit %d):%s%s" % (job, nominal.returncode, os.linesep, nominal.stderr))
        left = [p.name for p in temp.iterdir() if file_marker in p.name]
        if left:
            raise SystemExit(job + ": temporary files left behind: " + ", ".join(left))
        print("PASS: %s run, temporary files written in java.io.tmpdir and removed" % job)

        if job == "TEST_TMAP_TEMP_DIRECTORY":
            missing = output / "missing-temp"
            if missing.exists():
                raise SystemExit("Use an empty --output folder: " + str(missing) + " already exists")
            created = run(missing)
            if created.returncode != 0 or verdict not in created.stdout or not missing.is_dir():
                raise SystemExit("A missing java.io.tmpdir should be created by the job (exit %d):%s%s" % (
                    created.returncode, os.linesep, created.stderr))
            print("PASS: %s, a missing temporary directory is created when the job runs" % job)


if __name__ == "__main__":
    main()
