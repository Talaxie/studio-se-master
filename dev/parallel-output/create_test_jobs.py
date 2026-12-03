#!/usr/bin/env python3
"""Create an importable Talaxie project to check the parallel execution of output components.

The jobs only use an in-memory HSQLDB database.
TEST_PARALLEL_OUTPUT inserts rows with 3 threads, updates them with 2 threads, then fails unless every row was
written exactly once by the expected number of database sessions.
TEST_PARALLEL_OUTPUT_FAILURE inserts duplicate keys with 3 threads: it must fail.
TEST_PARALLEL_OUTPUT_HANDLED does the same with an OnSubjobError branch, which must run and see the error message;
TEST_SEQUENTIAL_HANDLED is the same job without parallel execution, as a reference for the exit code.
"""

import argparse
from pathlib import Path
import uuid
import xml.etree.ElementTree as ET
import zipfile

XMI = "http://www.omg.org/XMI"
PROCESS = "platform:/resource/org.talend.model/model/TalendFile.xsd"
PROPERTIES = "http://www.talend.org/properties"
for prefix, uri in [("xmi", XMI), ("talendfile", PROCESS), ("TalendProperties", PROPERTIES)]:
    ET.register_namespace(prefix, uri)

PROJECT = "PARALLEL_OUTPUT_TEST"
JOB = "TEST_PARALLEL_OUTPUT"
FAILURE_JOB = "TEST_PARALLEL_OUTPUT_FAILURE"
HANDLED_JOB = "TEST_PARALLEL_OUTPUT_HANDLED"
SEQUENTIAL_JOB = "TEST_SEQUENTIAL_HANDLED"
ROWS = 10500
UNIT_SIZE = 1000
INSERT_THREADS = 3
UPDATE_THREADS = 2

DDL = [
    "CREATE TABLE PARALLEL_T (ID INTEGER PRIMARY KEY, LABEL VARCHAR(50), INS_SESSION BIGINT, UPD_SESSION BIGINT)",
    # the triggers record which database session wrote each row: one session per thread is expected
    "CREATE TRIGGER PARALLEL_T_INS BEFORE INSERT ON PARALLEL_T REFERENCING NEW ROW AS NEWROW FOR EACH ROW"
    " SET NEWROW.INS_SESSION = SESSION_ID()",
    "CREATE TRIGGER PARALLEL_T_UPD BEFORE UPDATE ON PARALLEL_T REFERENCING NEW ROW AS NEWROW FOR EACH ROW"
    " SET NEWROW.UPD_SESSION = SESSION_ID()",
]

CHECK_QUERY = ("SELECT COUNT(*) AS NB, COUNT(DISTINCT ID) AS NB_ID,"
               " SUM(CASE WHEN LABEL = 'updated' THEN 1 ELSE 0 END) AS NB_UPDATED,"
               " COUNT(DISTINCT INS_SESSION) AS NB_INS_SESSIONS, COUNT(DISTINCT UPD_SESSION) AS NB_UPD_SESSIONS"
               " FROM PARALLEL_T")

CHECK_CODE = """int expected = Integer.parseInt(context.ROWS);
Integer inserted = (Integer) globalMap.get("tDBOutput_1_NB_LINE_INSERTED");
Integer updated = (Integer) globalMap.get("tDBOutput_2_NB_LINE_UPDATED");
String result = "rows=" + input_row.NB + ", distinct ids=" + input_row.NB_ID + ", updated rows=" + input_row.NB_UPDATED
        + ", insert sessions=" + input_row.NB_INS_SESSIONS + ", update sessions=" + input_row.NB_UPD_SESSIONS
        + ", NB_LINE_INSERTED=" + inserted + ", NB_LINE_UPDATED=" + updated;
if (input_row.NB != expected || input_row.NB_ID != expected || input_row.NB_UPDATED != expected
        || input_row.NB_INS_SESSIONS != %d || input_row.NB_UPD_SESSIONS != %d
        || inserted == null || inserted.intValue() != expected || updated == null || updated.intValue() != expected) {
    throw new RuntimeException("PARALLEL OUTPUT TEST FAILED: " + result + ", expected rows=" + expected);
}
System.out.println("PARALLEL OUTPUT TEST OK: " + result);
""" % (INSERT_THREADS, UPDATE_THREADS)

HANDLER_CODE = """System.out.println("PARALLEL OUTPUT ERROR HANDLER: " + globalMap.get("tDBOutput_1_ERROR_MESSAGE"));
"""


def java_string(value):
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


def parameter(parent, name, value, field="TEXT"):
    return ET.SubElement(parent, "elementParameter", field=field, name=name, value=value)


def schema(parent, name, columns, connector="FLOW"):
    metadata = ET.SubElement(parent, "metadata", connector=connector, name=name)
    for label, kind, key in columns:
        ET.SubElement(metadata, "column", name=label, type=kind, nullable="false" if key else "true",
                      key="true" if key else "false", length="50" if kind == "id_String" else "10", precision="0",
                      sourceType="VARCHAR" if kind == "id_String" else "INTEGER", usefulColumn="true", pattern="",
                      comment="", originalDbColumnName=label)


def node(parent, component, name, x, y):
    element = ET.SubElement(parent, "node", componentName=component, componentVersion="0.101",
                            posX=str(x), posY=str(y), offsetLabelX="0", offsetLabelY="0")
    parameter(element, "UNIQUE_NAME", name)
    return element


def hsqldb(element):
    for name, value, field in [("PROPERTY:PROPERTY_TYPE", "BUILT_IN", "TECHNICAL"),
                               ("RUNNING_MODE", "HSQLDB_IN_MEMORY", "CLOSED_LIST"),
                               ("DBNAME", '"paralleltest"', "TEXT"), ("USER", '"sa"', "TEXT"),
                               ("PASS", "context.DB_PASSWORD", "PASSWORD"), ("PROPERTIES", '""', "TEXT")]:
        parameter(element, name, value, field)


def link(parent, connector, style, label, source, target):
    connection = ET.SubElement(parent, "connection", connectorName=connector, label=label, lineStyle=style,
                               metaname=source, source=source, target=target, offsetLabelX="0", offsetLabelY="0")
    parameter(connection, "UNIQUE_NAME", label)


def fixed_flow(root, name, y, identifier, label, columns):
    source = node(root, "tFixedFlowInput", name, 96, y)
    parameter(source, "NB_ROWS", "Integer.parseInt(context.ROWS)")
    parameter(source, "USE_SINGLEMODE", "true", "RADIO")
    parameter(source, "USE_INTABLE", "false", "RADIO")
    parameter(source, "USE_INLINECONTENT", "false", "RADIO")
    values = ET.SubElement(source, "elementParameter", field="TABLE", name="VALUES")
    for column, value in [("ID", identifier), ("LABEL", java_string(label))]:
        ET.SubElement(values, "elementValue", elementRef="SCHEMA_COLUMN", value=column)
        ET.SubElement(values, "elementValue", elementRef="VALUE", value=value)
    schema(source, name, columns)


def db_output(root, name, y, action, threads, columns):
    sink = node(root, "tHSQLDbOutput", name, 416, y)
    hsqldb(sink)
    for key, value, field in [("TABLE", '"PARALLEL_T"', "DBTABLE"), ("TABLE_ACTION", "NONE", "CLOSED_LIST"),
                              ("DATA_ACTION", action, "CLOSED_LIST"), ("COMMIT_EVERY", "10000", "TEXT"),
                              ("DIE_ON_ERROR", "true", "CHECK")]:
        parameter(sink, key, value, field)
    if threads:
        parameter(sink, "PARALLELIZE", "true", "CHECK")
        parameter(sink, "PARALLELIZE_NUMBER", str(threads))
    schema(sink, name, columns)


def duplicate_key_job(columns, threads, handled):
    """A duplicate key fails the output component: in a thread when it is parallelized."""
    root = new_job()
    ddl_chain(root, DDL[:1])
    fixed_flow(root, "tFixedFlowInput_1", 160, 'Numeric.sequence("duplicate", 1, 1) % 4000', "inserted", columns)
    db_output(root, "tDBOutput_1", 160, "INSERT", threads, columns)
    link(root, "FLOW", "0", "row1", "tFixedFlowInput_1", "tDBOutput_1")
    link(root, "SUBJOB_OK", "1", "OnSubjobOk1", "tDBRow_1", "tFixedFlowInput_1")
    if handled:
        handler = node(root, "tJava", "tJava_1", 96, 288)
        parameter(handler, "CODE", HANDLER_CODE, "MEMO_JAVA")
        link(root, "SUBJOB_ERROR", "4", "OnSubjobError1", "tFixedFlowInput_1", "tJava_1")
    return root


def new_job():
    root = ET.Element(f"{{{PROCESS}}}ProcessType", {f"{{{XMI}}}version": "2.0", "defaultContext": "Default",
                                                   "jobType": "Standard"})
    context = ET.SubElement(root, "context", name="Default", confirmationNeeded="false")
    for key, value, kind in [("ROWS", str(ROWS), "id_String"), ("DB_PASSWORD", "", "id_Password")]:
        ET.SubElement(context, "contextParameter", name=key, type=kind, value=value, prompt=key, promptNeeded="false")
    parameters = ET.SubElement(root, "parameters")
    for key in ["STATANDLOG_USE_PROJECT_SETTINGS", "IMPLICITCONTEXT_USE_PROJECT_SETTINGS", "MULTI_THREAD_EXECATION"]:
        parameter(parameters, key, "false", "CHECK")
    # number of rows handed over to a thread at once: several buffers per thread with the default ROWS
    parameter(parameters, "PARALLELIZE_UNIT_SIZE", str(UNIT_SIZE))
    return root


def ddl_chain(root, statements):
    for index, statement in enumerate(statements, start=1):
        ddl = node(root, "tHSQLDbRow", "tDBRow_%d" % index, 96 + 160 * (index - 1), 32)
        hsqldb(ddl)
        parameter(ddl, "QUERY", java_string(statement), "MEMO_SQL")
        parameter(ddl, "DIE_ON_ERROR", "true", "CHECK")
        schema(ddl, "tDBRow_%d" % index, [])
        if index > 1:
            link(root, "SUBJOB_OK", "1", "OnSubjobOk%d" % (index - 1), "tDBRow_%d" % (index - 1), "tDBRow_%d" % index)


def write_xml(path, root):
    path.parent.mkdir(parents=True, exist_ok=True)
    ET.indent(root, space="  ")
    ET.ElementTree(root).write(path, encoding="UTF-8", xml_declaration=True)


def write_job(project, name, root):
    folder = project / "process"
    write_xml(folder / (name + "_0.1.item"), root)
    ids = ["_" + uuid.uuid4().hex for _ in range(4)]
    properties = ET.Element(f"{{{XMI}}}XMI", {f"{{{XMI}}}version": "2.0"})
    ET.SubElement(properties, f"{{{PROPERTIES}}}Property", {f"{{{XMI}}}id": ids[0], "id": ids[1], "label": name,
                                                           "displayName": name, "version": "0.1", "item": ids[3],
                                                           "statusCode": ""})
    ET.SubElement(properties, f"{{{PROPERTIES}}}ItemState", {f"{{{XMI}}}id": ids[2], "path": ""})
    item = ET.SubElement(properties, f"{{{PROPERTIES}}}ProcessItem", {f"{{{XMI}}}id": ids[3], "property": ids[0],
                                                                      "state": ids[2]})
    ET.SubElement(item, "process", href=name + "_0.1.item#/")
    write_xml(folder / (name + "_0.1.properties"), properties)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    project = output / PROJECT

    eclipse = ET.Element("projectDescription")
    ET.SubElement(eclipse, "name").text = PROJECT
    ET.SubElement(eclipse, "comment")
    ET.SubElement(eclipse, "projects")
    ET.SubElement(eclipse, "buildSpec")
    ET.SubElement(ET.SubElement(eclipse, "natures"), "nature").text = "org.talend.core.talendnature"
    write_xml(project / ".project", eclipse)
    write_xml(project / "talend.project", ET.Element(f"{{{PROPERTIES}}}Project", {
        f"{{{XMI}}}version": "2.0", f"{{{XMI}}}id": "_ParallelOutputProject", "label": PROJECT,
        "technicalLabel": PROJECT, "language": "java"}))

    columns = [("ID", "id_Integer", True), ("LABEL", "id_String", False)]

    # nominal job
    root = new_job()
    ddl_chain(root, DDL)
    fixed_flow(root, "tFixedFlowInput_1", 160, 'Numeric.sequence("parallel_insert", 1, 1)', "inserted", columns)
    db_output(root, "tDBOutput_1", 160, "INSERT", INSERT_THREADS, columns)
    fixed_flow(root, "tFixedFlowInput_2", 288, 'Numeric.sequence("parallel_update", 1, 1)', "updated", columns)
    db_output(root, "tDBOutput_2", 288, "UPDATE", UPDATE_THREADS, columns)
    check_columns = [(name, "id_Integer", False)
                     for name in ["NB", "NB_ID", "NB_UPDATED", "NB_INS_SESSIONS", "NB_UPD_SESSIONS"]]
    check = node(root, "tHSQLDbInput", "tDBInput_1", 96, 416)
    hsqldb(check)
    parameter(check, "QUERY", java_string(CHECK_QUERY), "MEMO_SQL")
    schema(check, "tDBInput_1", check_columns)
    verdict = node(root, "tJavaRow", "tJavaRow_1", 416, 416)
    parameter(verdict, "CODE", CHECK_CODE, "MEMO_JAVA")
    schema(verdict, "tJavaRow_1", check_columns)
    link(root, "FLOW", "0", "row1", "tFixedFlowInput_1", "tDBOutput_1")
    link(root, "FLOW", "0", "row2", "tFixedFlowInput_2", "tDBOutput_2")
    link(root, "FLOW", "0", "row3", "tDBInput_1", "tJavaRow_1")
    for index, (source, target) in enumerate([("tDBRow_%d" % len(DDL), "tFixedFlowInput_1"),
                                             ("tFixedFlowInput_1", "tFixedFlowInput_2"),
                                             ("tFixedFlowInput_2", "tDBInput_1")], start=len(DDL)):
        link(root, "SUBJOB_OK", "1", "OnSubjobOk%d" % index, source, target)
    write_job(project, JOB, root)

    write_job(project, FAILURE_JOB, duplicate_key_job(columns, INSERT_THREADS, False))
    write_job(project, HANDLED_JOB, duplicate_key_job(columns, INSERT_THREADS, True))
    write_job(project, SEQUENTIAL_JOB, duplicate_key_job(columns, 0, True))

    archive = output / "parallel-output-test-jobs.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as zipped:
        for path in sorted(project.rglob("*")):
            if path.is_file():
                zipped.write(path, path.relative_to(output))
    print(archive)


if __name__ == "__main__":
    main()
