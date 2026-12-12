#!/usr/bin/env python3
"""Create an importable Talaxie project to check where tMap and tUniqRow store their temporary data.

TEST_TMAP_TEMP_DIRECTORY joins two generated flows in a tMap whose lookup has "Store temp data" enabled and whose
"Temp data directory path" is left empty.
TEST_TUNIQROW_TEMP_DIRECTORY removes the duplicates of a generated flow in a tUniqRow with "Use of disk" enabled and
no "Directory for temp files".
Each job checks its result, and that its temporary files are written in the java.io.tmpdir of the JVM that runs it.
"""

import argparse
from pathlib import Path
import uuid
import xml.etree.ElementTree as ET
import zipfile

XMI = "http://www.omg.org/XMI"
XSI = "http://www.w3.org/2001/XMLSchema-instance"
PROCESS = "platform:/resource/org.talend.model/model/TalendFile.xsd"
PROPERTIES = "http://www.talend.org/properties"
MAPPER = "http://www.talend.org/mapper"
for prefix, uri in [("xmi", XMI), ("xsi", XSI), ("talendfile", PROCESS), ("TalendProperties", PROPERTIES)]:
    ET.register_namespace(prefix, uri)

PROJECT = "TMAP_TEMP_DIRECTORY_TEST"
JOB = "TEST_TMAP_TEMP_DIRECTORY"
UNIQ_JOB = "TEST_TUNIQROW_TEMP_DIRECTORY"
ROWS = 1000
# rows kept in memory before a file is written: several files per component with the default ROWS
ROWS_BUFFER_SIZE = 300
COLUMNS = [("ID", "id_Integer"), ("LABEL", "id_String")]

ROW_CODE = """if (!"lookup".equals(input_row.LABEL)) {
    throw new RuntimeException("TMAP TEMP DIRECTORY TEST FAILED: unexpected label " + input_row.LABEL);
}
if (globalMap.get("joined") == null) {
    // first joined row: the files of the lookup are still on disk
    String[] files = new java.io.File(System.getProperty("java.io.tmpdir")).list(
            (folder, name) -> name.startsWith(jobName + "_tMapData_"));
    globalMap.put("tempFiles", files == null ? 0 : files.length);
    globalMap.put("joined", 0);
}
globalMap.put("joined", ((Integer) globalMap.get("joined")) + 1);
"""

CHECK_CODE = """int expected = Integer.parseInt(context.ROWS);
Integer joined = (Integer) globalMap.get("joined");
Integer tempFiles = (Integer) globalMap.get("tempFiles");
String result = "joined rows=" + joined + ", temporary files in java.io.tmpdir=" + tempFiles;
if (joined == null || joined.intValue() != expected || tempFiles == null || tempFiles.intValue() == 0) {
    throw new RuntimeException("TMAP TEMP DIRECTORY TEST FAILED: " + result + ", expected rows=" + expected);
}
System.out.println("TMAP TEMP DIRECTORY TEST OK: " + result);
"""

UNIQ_ROW_CODE = """if (globalMap.get("uniques") == null) {
    // first unique row: the sorted files are still on disk
    String[] files = new java.io.File(System.getProperty("java.io.tmpdir")).list(
            (folder, name) -> name.startsWith(jobName + "_tUniqRow_1_"));
    globalMap.put("tempFiles", files == null ? 0 : files.length);
    globalMap.put("uniques", 0);
}
globalMap.put("uniques", ((Integer) globalMap.get("uniques")) + 1);
"""

UNIQ_CHECK_CODE = """int expected = Integer.parseInt(context.ROWS) / 2;
Integer uniques = (Integer) globalMap.get("uniques");
Integer tempFiles = (Integer) globalMap.get("tempFiles");
String result = "unique rows=" + uniques + ", temporary files in java.io.tmpdir=" + tempFiles;
if (uniques == null || uniques.intValue() != expected || tempFiles == null || tempFiles.intValue() == 0) {
    throw new RuntimeException("TUNIQROW TEMP DIRECTORY TEST FAILED: " + result + ", expected rows=" + expected);
}
System.out.println("TUNIQROW TEMP DIRECTORY TEST OK: " + result);
"""


def parameter(parent, name, value, field="TEXT"):
    return ET.SubElement(parent, "elementParameter", field=field, name=name, value=value)


def schema(parent, name, connector="FLOW"):
    metadata = ET.SubElement(parent, "metadata", connector=connector, name=name)
    for label, kind in COLUMNS:
        ET.SubElement(metadata, "column", name=label, type=kind, nullable="true", key="false",
                      length="50" if kind == "id_String" else "10", precision="0", usefulColumn="true", pattern="",
                      comment="", originalDbColumnName=label)


def node(parent, component, name, x, y):
    element = ET.SubElement(parent, "node", componentName=component, componentVersion="0.101",
                            posX=str(x), posY=str(y), offsetLabelX="0", offsetLabelY="0")
    parameter(element, "UNIQUE_NAME", name)
    return element


def link(parent, connector, style, label, source, target, metaname=None):
    connection = ET.SubElement(parent, "connection", connectorName=connector, label=label, lineStyle=style,
                               metaname=metaname or source, source=source, target=target, offsetLabelX="0",
                               offsetLabelY="0")
    parameter(connection, "UNIQUE_NAME", label)


def fixed_flow(root, name, y, label, identifier=None):
    source = node(root, "tFixedFlowInput", name, 96, y)
    parameter(source, "NB_ROWS", "Integer.parseInt(context.ROWS)")
    parameter(source, "USE_SINGLEMODE", "true", "RADIO")
    parameter(source, "USE_INTABLE", "false", "RADIO")
    parameter(source, "USE_INLINECONTENT", "false", "RADIO")
    values = ET.SubElement(source, "elementParameter", field="TABLE", name="VALUES")
    for column, value in [("ID", identifier or 'Numeric.sequence("%s", 1, 1)' % label), ("LABEL", '"%s"' % label)]:
        ET.SubElement(values, "elementValue", elementRef="SCHEMA_COLUMN", value=column)
        ET.SubElement(values, "elementValue", elementRef="VALUE", value=value)
    schema(source, name)


def mapper_table(data, tag, name, expressions, **attributes):
    table = ET.SubElement(data, tag, sizeState="INTERMEDIATE", name=name, **attributes)
    for label, kind in COLUMNS:
        entry = ET.SubElement(table, "mapperTableEntries", name=label, type=kind, nullable="true")
        if label in expressions:
            entry.set("expression", expressions[label])
            if tag == "inputTables":
                entry.set("operator", "=")


def new_job():
    root = ET.Element(f"{{{PROCESS}}}ProcessType", {f"{{{XMI}}}version": "2.0", "defaultContext": "Default",
                                                   "jobType": "Standard"})
    # only used in the value of xsi:type, so ElementTree does not declare it by itself
    root.set("xmlns:TalendMapper", MAPPER)
    context = ET.SubElement(root, "context", name="Default", confirmationNeeded="false")
    ET.SubElement(context, "contextParameter", name="ROWS", type="id_String", value=str(ROWS), prompt="ROWS",
                  promptNeeded="false")
    parameters = ET.SubElement(root, "parameters")
    for key in ["STATANDLOG_USE_PROJECT_SETTINGS", "IMPLICITCONTEXT_USE_PROJECT_SETTINGS", "MULTI_THREAD_EXECATION"]:
        parameter(parameters, key, "false", "CHECK")
    return root


def mapper_job():
    root = new_job()
    fixed_flow(root, "tFixedFlowInput_1", 96, "main")
    fixed_flow(root, "tFixedFlowInput_2", 288, "lookup")

    mapper = node(root, "tMap", "tMap_1", 352, 96)
    parameter(mapper, "MAP", "", "EXTERNAL")
    # left empty on purpose: this is the case under test
    parameter(mapper, "TEMPORARY_DATA_DIRECTORY", "", "DIRECTORY")
    parameter(mapper, "ROWS_BUFFER_SIZE", str(ROWS_BUFFER_SIZE))
    parameter(mapper, "DIE_ON_ERROR", "true", "CHECK")
    schema(mapper, "out1")
    data = ET.SubElement(mapper, "nodeData", {f"{{{XSI}}}type": "TalendMapper:MapperData"})
    ET.SubElement(data, "uiProperties")
    ET.SubElement(data, "varTables", sizeState="INTERMEDIATE", name="Var", minimized="true")
    mapper_table(data, "outputTables", "out1", {"ID": "row1.ID", "LABEL": "row2.LABEL"})
    mapper_table(data, "inputTables", "row1", {}, matchingMode="UNIQUE_MATCH", lookupMode="LOAD_ONCE")
    mapper_table(data, "inputTables", "row2", {"ID": "row1.ID"}, matchingMode="UNIQUE_MATCH",
                 lookupMode="LOAD_ONCE", innerJoin="true", persistent="true")

    row = node(root, "tJavaRow", "tJavaRow_1", 608, 96)
    parameter(row, "CODE", ROW_CODE, "MEMO_JAVA")
    schema(row, "tJavaRow_1")
    check = node(root, "tJava", "tJava_1", 96, 480)
    parameter(check, "CODE", CHECK_CODE, "MEMO_JAVA")

    link(root, "FLOW", "0", "row1", "tFixedFlowInput_1", "tMap_1")
    link(root, "FLOW", "8", "row2", "tFixedFlowInput_2", "tMap_1")
    link(root, "FLOW", "0", "out1", "tMap_1", "tJavaRow_1", metaname="out1")
    link(root, "SUBJOB_OK", "1", "OnSubjobOk1", "tFixedFlowInput_1", "tJava_1")
    return root


def uniq_job():
    root = new_job()
    # every key twice
    fixed_flow(root, "tFixedFlowInput_1", 96, "row",
               'Numeric.sequence("uniq", 0, 1) % (Integer.parseInt(context.ROWS) / 2)')

    uniq = node(root, "tUniqRow", "tUniqRow_1", 352, 96)
    keys = ET.SubElement(uniq, "elementParameter", field="TABLE", name="UNIQUE_KEY")
    for label, _ in COLUMNS:
        ET.SubElement(keys, "elementValue", elementRef="SCHEMA_COLUMN", value=label)
        ET.SubElement(keys, "elementValue", elementRef="KEY_ATTRIBUTE", value="true" if label == "ID" else "false")
        ET.SubElement(keys, "elementValue", elementRef="CASE_SENSITIVE", value="false")
    parameter(uniq, "IS_VIRTUAL_COMPONENT", "true", "CHECK")
    parameter(uniq, "BUFFER_SIZE", str(ROWS_BUFFER_SIZE), "OPENED_LIST")
    # left empty on purpose: this is the case under test
    parameter(uniq, "TEMP_DIRECTORY", "", "DIRECTORY")
    schema(uniq, "tUniqRow_1")
    schema(uniq, "UNIQUE", "UNIQUE")
    schema(uniq, "DUPLICATE", "DUPLICATE")

    row = node(root, "tJavaRow", "tJavaRow_1", 608, 96)
    parameter(row, "CODE", UNIQ_ROW_CODE, "MEMO_JAVA")
    schema(row, "tJavaRow_1")
    check = node(root, "tJava", "tJava_1", 96, 288)
    parameter(check, "CODE", UNIQ_CHECK_CODE, "MEMO_JAVA")

    link(root, "FLOW", "0", "row1", "tFixedFlowInput_1", "tUniqRow_1")
    link(root, "UNIQUE", "0", "row2", "tUniqRow_1", "tJavaRow_1")
    link(root, "SUBJOB_OK", "1", "OnSubjobOk1", "tFixedFlowInput_1", "tJava_1")
    return root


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
        f"{{{XMI}}}version": "2.0", f"{{{XMI}}}id": "_TMapTempDirectoryProject", "label": PROJECT,
        "technicalLabel": PROJECT, "language": "java"}))
    write_job(project, JOB, mapper_job())
    write_job(project, UNIQ_JOB, uniq_job())

    archive = output / "tmap-temp-directory-test-jobs.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as zipped:
        for path in sorted(project.rglob("*")):
            if path.is_file():
                zipped.write(path, path.relative_to(output))
    print(archive)


if __name__ == "__main__":
    main()
