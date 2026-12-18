// ============================================================================
//
// Copyright (C) 2006-2021 Talaxie Inc. - www.deilink.fr
//
// This source code is available under agreement available at
// %InstallDIR%\features\org.talend.rcp.branding.%PRODUCTNAME%\%PRODUCTNAME%license.txt
//
// You should have received a copy of the agreement
// along with this program; if not, write to Talaxie SA
// 9 rue Pages 92150 Suresnes, France
//
// ============================================================================
package org.talend.designer.core.ui.editor.cmd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.draw2d.geometry.Dimension;
import org.eclipse.draw2d.geometry.Point;
import org.eclipse.draw2d.geometry.Rectangle;
import org.junit.Test;
import org.talend.core.model.components.IComponent;
import org.talend.core.model.process.EConnectionType;
import org.talend.core.model.process.IConnection;
import org.talend.core.model.process.IProcess2;
import org.talend.designer.core.ui.editor.cmd.JobGraphLayout.Link;
import org.talend.designer.core.ui.editor.nodecontainer.NodeContainer;
import org.talend.designer.core.ui.editor.nodes.Node;
import org.talend.designer.core.ui.editor.subjobcontainer.SubjobContainer;

public class JobAutoLayoutCommandTest {

    @Test
    public void arrangesLifecycleChainsAndMainFlowAndSupportsUndoAndRedo() {
        IProcess2 process = mock(IProcess2.class);
        SubjobContainer mainSubjob = mock(SubjobContainer.class);
        Node preJob = node(process, null, "tPrejob", 320, 320);
        Node init = node(process, null, "tInit", 128, 320);
        Node input = node(process, mainSubjob, "tInput", 384, 128);
        Node transform = node(process, mainSubjob, "tTransform", 192, 256);
        Node output = node(process, mainSubjob, "tOutput", 96, 128);
        Node postJob = node(process, null, "tPostjob", 288, 32);
        Node cleanup = node(process, null, "tCleanup", 160, 32);
        List<Node> nodes = List.of(preJob, init, input, transform, output, postJob, cleanup);
        when(process.getGraphicalNodes()).thenAnswer(invocation -> nodes);
        connect(preJob, init, EConnectionType.ON_COMPONENT_OK);
        connect(input, transform, EConnectionType.FLOW_MAIN);
        connect(transform, output, EConnectionType.FLOW_MAIN);
        connect(postJob, cleanup, EConnectionType.ON_COMPONENT_OK);
        List<Point> startingPositions = nodes.stream().map(node -> node.getLocation().getCopy()).toList();

        JobAutoLayoutCommand command = new JobAutoLayoutCommand(process);

        assertTrue(command.canExecute());
        command.execute();
        assertTrue(preJob.getLocation().x < init.getLocation().x);
        assertTrue(input.getLocation().x < transform.getLocation().x);
        assertTrue(transform.getLocation().x < output.getLocation().x);
        assertTrue(postJob.getLocation().x < cleanup.getLocation().x);
        assertTrue(Math.max(preJob.getLocation().y, init.getLocation().y) < input.getLocation().y);
        assertTrue(output.getLocation().y < Math.min(postJob.getLocation().y, cleanup.getLocation().y));
        List<Point> arrangedPositions = nodes.stream().map(node -> node.getLocation().getCopy()).toList();
        assertFalse(new JobAutoLayoutCommand(process).canExecute());
        command.undo();
        assertEquals(startingPositions, nodes.stream().map(Node::getLocation).toList());
        command.redo();
        assertEquals(arrangedPositions, nodes.stream().map(Node::getLocation).toList());
    }

    @Test
    public void laysOutBranchesWithWideLabelsAndDisconnectedOrCyclicComponents() {
        Map<String, Dimension> sizes = new LinkedHashMap<>();
        sizes.put("start", new Dimension(192, 48));
        sizes.put("left", new Dimension(64, 64));
        sizes.put("right", new Dimension(192, 80));
        sizes.put("end", new Dimension(64, 64));
        sizes.put("single", new Dimension(64, 64));
        sizes.put("cycleA", new Dimension(64, 64));
        sizes.put("cycleB", new Dimension(64, 64));
        List<Link<String>> links = List.of(new Link<>("start", "left", true), new Link<>("start", "right", true),
                new Link<>("left", "end", true), new Link<>("right", "end", false), new Link<>("right", "end", true),
                new Link<>("cycleA", "cycleB", false), new Link<>("cycleB", "cycleA", false),
                new Link<>("single", "single", false));

        Map<String, Point> positions = JobGraphLayout.arrange(sizes, links, 32);

        assertEquals(sizes.keySet(), positions.keySet());
        assertTrue(positions.get("start").x < positions.get("left").x);
        assertTrue(positions.get("start").x < positions.get("right").x);
        assertTrue(positions.get("left").x < positions.get("end").x);
        assertTrue(positions.get("right").x < positions.get("end").x);
        List<Rectangle> rectangles = new ArrayList<>();
        positions.forEach((name, point) -> {
            assertEquals(0, point.x % 32);
            assertEquals(0, point.y % 32);
            Rectangle bounds = new Rectangle(point, sizes.get(name));
            assertTrue(rectangles.stream().noneMatch(bounds::intersects));
            rectangles.add(bounds);
        });
    }

    @Test
    public void readOnlyJobCannotBeArranged() {
        IProcess2 process = mock(IProcess2.class);
        when(process.isReadOnly()).thenReturn(true);
        assertFalse(new JobAutoLayoutCommand(process).canExecute());
    }

    private static Node node(IProcess2 process, SubjobContainer subjob, String name, int x, int y) {
        Node node = mock(Node.class);
        IComponent component = mock(IComponent.class);
        NodeContainer container = mock(NodeContainer.class);
        AtomicReference<Point> position = new AtomicReference<>(new Point(x, y));
        when(node.getProcess()).thenReturn(process);
        when(node.getSize()).thenReturn(new Dimension(32, 32));
        when(node.getLocation()).thenAnswer(invocation -> position.get());
        doAnswer(invocation -> {
            position.set(invocation.getArgument(0));
            return null;
        }).when(node).setLocation(any(Point.class));
        when(component.getName()).thenReturn(name);
        when(node.getComponent()).thenReturn(component);
        when(node.getNodeContainer()).thenReturn(container);
        when(container.getSubjobContainer()).thenReturn(subjob);
        when(container.getNodeContainerRectangle()).thenAnswer(invocation -> new Rectangle(position.get(), node.getSize()));
        return node;
    }

    private static void connect(Node from, Node to, EConnectionType type) {
        IConnection connection = mock(IConnection.class);
        when(connection.getTarget()).thenReturn(to);
        when(connection.getLineStyle()).thenReturn(type);
        when(from.getOutgoingConnections()).thenAnswer(invocation -> List.of(connection));
    }
}
