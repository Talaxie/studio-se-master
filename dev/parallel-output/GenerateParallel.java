import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.talend.core.model.metadata.IMetadataTable;
import org.talend.core.model.metadata.MetadataColumn;
import org.talend.core.model.metadata.MetadataTable;
import org.talend.core.model.process.EConnectionType;
import org.talend.core.model.process.EParameterFieldType;
import org.talend.core.model.process.IConnection;
import org.talend.core.model.process.IElementParameter;
import org.talend.core.model.process.INode;
import org.talend.core.model.process.IProcess;
import org.talend.designer.codegen.config.CodeGeneratorArgument;

/**
 * Runs the real tAsyncOut / tAsyncIn JET emitters against the minimal model built by
 * DataProcess.checkUseParallelize() for a parallelized component named tDBOutput_1:
 * row1 -> tAsyncOut_tDBOutput_1, and tAsyncIn_tDBOutput_1 -> pRow_row1 -> tDBOutput_1.
 */
public class GenerateParallel {

    static Object fallback(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        return null;
    }

    static IElementParameter parameter(String name, String value) {
        return (IElementParameter) Proxy.newProxyInstance(GenerateParallel.class.getClassLoader(),
                new Class<?>[] { IElementParameter.class }, (p, m, a) -> {
                    switch (m.getName()) {
                    case "getName": return name;
                    case "getVariableName": return "__" + name + "__";
                    case "getValue": return value;
                    case "getFieldType": return EParameterFieldType.TEXT;
                    default: return fallback(m.getReturnType());
                    }
                });
    }

    static IConnection connection(String name) {
        return (IConnection) Proxy.newProxyInstance(GenerateParallel.class.getClassLoader(),
                new Class<?>[] { IConnection.class }, (p, m, a) -> {
                    switch (m.getName()) {
                    case "getName": case "getUniqueName": return name;
                    case "getConnectorName": return "FLOW";
                    case "getLineStyle": return EConnectionType.FLOW_MAIN;
                    default: return fallback(m.getReturnType());
                    }
                });
    }

    static INode node(String name, IProcess[] process, IMetadataTable schema, List<IConnection> incoming,
            List<IConnection> outgoing, Map<String, String> values) {
        List<IElementParameter> parameters = new ArrayList<>();
        values.forEach((k, v) -> parameters.add(parameter(k, v)));
        return (INode) Proxy.newProxyInstance(GenerateParallel.class.getClassLoader(), new Class<?>[] { INode.class },
                (p, m, a) -> {
                    switch (m.getName()) {
                    case "getUniqueName": return name;
                    case "getProcess": return process[0];
                    case "getElementParametersWithChildrens": case "getElementParameters": return parameters;
                    case "getMetadataList": return Collections.singletonList(schema);
                    case "getIncomingConnections": return incoming;
                    case "getOutgoingConnections": return outgoing;
                    default: return fallback(m.getReturnType());
                    }
                });
    }

    static String emit(String emitterClass, INode node) throws Exception {
        CodeGeneratorArgument argument = new CodeGeneratorArgument();
        argument.setNode(node);
        Class<?> emitter = Class.forName(emitterClass);
        return (String) emitter.getMethod("generate", Object.class).invoke(emitter.getConstructor().newInstance(), argument);
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[0]);
        IMetadataTable schema = new MetadataTable();
        for (String[] column : new String[][] { { "ID", "id_Integer" }, { "LABEL", "id_String" }, { "EXTRA", "id_Dynamic" } }) {
            MetadataColumn c = new MetadataColumn();
            c.setLabel(column[0]);
            c.setOriginalDbColumnName(column[0]);
            c.setTalendType(column[1]);
            c.setNullable(true);
            schema.getListColumns().add(c);
        }
        for (String variant : new String[] { "default", "keepEmpty", "log4j" }) {
            IProcess[] process = new IProcess[1];
            Map<String, String> outValues = new LinkedHashMap<>();
            // job setting and component parameter are copied as typed by the user: plain numbers or expressions
            outValues.put("UNIT_SIZE", "context.unitSize");
            outValues.put("PARALLELIZE_NUMBER", "2");
            outValues.put("PARALLELIZE_KEEP_EMPTY", String.valueOf("keepEmpty".equals(variant)));
            INode asyncOut = node("tAsyncOut_tDBOutput_1", process, schema, Arrays.asList(connection("row1")),
                    Collections.emptyList(), outValues);
            INode asyncIn = node("tAsyncIn_tDBOutput_1", process, schema, Collections.emptyList(),
                    Arrays.asList(connection("pRow_row1")), new LinkedHashMap<>());
            List<IElementParameter> processParameters = Arrays.asList(parameter("LOG4J_ACTIVATE",
                    String.valueOf("log4j".equals(variant))));
            process[0] = (IProcess) Proxy.newProxyInstance(GenerateParallel.class.getClassLoader(),
                    new Class<?>[] { IProcess.class }, (p, m, a) -> {
                        switch (m.getName()) {
                        case "getGeneratingNodes": case "getGraphicalNodes": return Arrays.asList(asyncOut, asyncIn);
                        case "getElementParametersWithChildrens": case "getElementParameters": return processParameters;
                        default: return fallback(m.getReturnType());
                        }
                    });
            for (String part : new String[] { "begin", "main", "end", "finally" }) {
                Files.writeString(out.resolve("out-" + part + "-" + variant + ".fragment"),
                        emit("ParallelOut" + part, asyncOut));
            }
            for (String part : new String[] { "begin", "end" }) {
                Files.writeString(out.resolve("in-" + part + "-" + variant + ".fragment"), emit("ParallelIn" + part, asyncIn));
            }
        }
    }
}
