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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.draw2d.geometry.Dimension;
import org.eclipse.draw2d.geometry.Point;
import org.eclipse.draw2d.geometry.Rectangle;
import org.eclipse.gef.commands.CompoundCommand;
import org.talend.core.model.process.IConnection;
import org.talend.core.model.process.IConnectionCategory;
import org.talend.core.model.process.INode;
import org.talend.core.model.process.IProcess2;
import org.talend.designer.core.i18n.Messages;
import org.talend.designer.core.ui.editor.cmd.JobGraphLayout.Link;
import org.talend.designer.core.ui.editor.jobletcontainer.AbstractJobletContainer;
import org.talend.designer.core.ui.editor.nodes.Node;
import org.talend.designer.core.ui.editor.subjobcontainer.SubjobContainer;

public final class JobAutoLayoutCommand extends CompoundCommand {

    private static final int GRID = Node.DEFAULT_SIZE;

    private enum Section {
        PRE_JOB, MAIN, POST_JOB
    }

    private static final class Group {

        private final List<Node> nodes = new ArrayList<>();

        private Section section = Section.MAIN;

        private final Map<Node, Point> offsets = new LinkedHashMap<>();

        private final Dimension size = new Dimension();
    }

    public JobAutoLayoutCommand(IProcess2 process) {
        super(Messages.getString("JobAutoLayoutAction.Label")); //$NON-NLS-1$
        if (process.isReadOnly()) {
            return;
        }
        List<Node> graphicalNodes = process.getGraphicalNodes().stream()
                .filter(Node.class::isInstance).map(Node.class::cast).toList();
        List<Node> nodes = graphicalNodes.stream()
                .filter(node -> node.getJobletNode() == null && node.getNodeContainer() != null).toList();
        if (nodes.isEmpty() || nodes.stream().anyMatch(Node::isReadOnly)) {
            return;
        }

        Map<Node, Group> groupByNode = groupNodes(nodes);
        List<Link<Node>> links = getLinks(nodes);
        Map<Group, List<Link<Node>>> internalLinks = new LinkedHashMap<>();
        List<Link<Group>> groupLinks = new ArrayList<>();
        for (Link<Node> link : links) {
            Group source = groupByNode.get(link.source());
            Group target = groupByNode.get(link.target());
            if (source == target) {
                internalLinks.computeIfAbsent(source, key -> new ArrayList<>()).add(link);
            } else {
                groupLinks.add(new Link<>(source, target, link.primary()));
            }
        }

        Set<Group> groups = new LinkedHashSet<>(groupByNode.values());
        for (Group group : groups) {
            arrangeGroup(group, internalLinks.getOrDefault(group, List.of()));
        }
        Map<Node, Point> positions = placeSections(groups, groupLinks);
        Set<Node> movingNodes = new HashSet<>(nodes);
        // An expanded Joblet moves its internal nodes with its parent.
        graphicalNodes.stream().filter(node -> movingNodes.contains(node.getJobletNode())).forEach(movingNodes::add);
        for (Node node : nodes) {
            Point position = positions.get(node);
            if (!node.getLocation().equals(position)) {
                add(new MoveNodeCommand(node, position, movingNodes));
            }
        }
    }

    private static Map<Node, Group> groupNodes(List<Node> nodes) {
        Map<SubjobContainer, Group> groups = new LinkedHashMap<>();
        Map<Node, Group> groupByNode = new LinkedHashMap<>();
        for (Node node : nodes) {
            SubjobContainer subjob = node.getNodeContainer().getSubjobContainer();
            Group group = subjob == null ? new Group() : groups.computeIfAbsent(subjob, key -> new Group());
            group.nodes.add(node);
            groupByNode.put(node, group);
            String component = node.getComponent().getName();
            if ("tPrejob".equals(component)) { //$NON-NLS-1$
                group.section = Section.PRE_JOB;
            } else if ("tPostjob".equals(component)) { //$NON-NLS-1$
                group.section = Section.POST_JOB;
            }
        }
        return groupByNode;
    }

    private static List<Link<Node>> getLinks(List<Node> nodes) {
        Set<Node> visibleNodes = new HashSet<>(nodes);
        List<Link<Node>> links = new ArrayList<>();
        for (Node source : nodes) {
            for (IConnection connection : source.getOutgoingConnections()) {
                INode target = connection.getTarget();
                if (target != null && target.getJobletNode() != null) {
                    target = target.getJobletNode();
                }
                if (!visibleNodes.contains(target) || source == target) {
                    continue;
                }
                boolean primary = connection.getLineStyle().hasConnectionCategory(IConnectionCategory.MAIN)
                        || connection.getLineStyle().hasConnectionCategory(IConnectionCategory.DEPENDENCY);
                links.add(new Link<>(source, (Node) target, primary));
            }
        }
        return links;
    }

    private static void arrangeGroup(Group group, List<Link<Node>> links) {
        Map<Node, Dimension> sizes = new LinkedHashMap<>();
        Map<Node, Point> anchors = new LinkedHashMap<>();
        for (Node node : group.nodes) {
            Rectangle bounds = node.getNodeContainer() instanceof AbstractJobletContainer joblet
                    ? joblet.getJobletContainerRectangle() : node.getNodeContainer().getNodeContainerRectangle();
            Point position = node.getLocation();
            int left = Math.floorDiv(Math.min(bounds.x, position.x), GRID) * GRID;
            int top = Math.floorDiv(Math.min(bounds.y, position.y), GRID) * GRID;
            sizes.put(node, new Dimension(Math.max(bounds.right(), position.x + node.getSize().width) - left,
                    Math.max(bounds.bottom(), position.y + node.getSize().height) - top));
            anchors.put(node, position.getTranslated(-left, -top));
        }
        JobGraphLayout.arrange(sizes, links, GRID).forEach((node, slot) -> {
            group.offsets.put(node, slot.getTranslated(anchors.get(node)));
            Dimension size = sizes.get(node);
            group.size.width = Math.max(group.size.width, slot.x + size.width);
            group.size.height = Math.max(group.size.height, slot.y + size.height);
        });
    }

    private static Map<Node, Point> placeSections(Set<Group> groups, List<Link<Group>> links) {
        Map<Group, Set<Group>> successors = new LinkedHashMap<>();
        for (Link<Group> link : links) {
            if (link.primary()) {
                successors.computeIfAbsent(link.source(), key -> new LinkedHashSet<>()).add(link.target());
            }
        }
        Set<Group> preJob = reachableGroups(groups, successors, Section.PRE_JOB);
        Set<Group> postJob = reachableGroups(groups, successors, Section.POST_JOB);
        for (Group group : groups) {
            if (group.section == Section.MAIN && preJob.contains(group) != postJob.contains(group)) {
                group.section = preJob.contains(group) ? Section.PRE_JOB : Section.POST_JOB;
            }
        }

        Map<Node, Point> positions = new LinkedHashMap<>();
        int top = 2 * GRID;
        for (Section section : Section.values()) {
            Map<Group, Dimension> sizes = new LinkedHashMap<>();
            groups.stream().filter(group -> group.section == section).forEach(group -> sizes.put(group, group.size));
            if (sizes.isEmpty()) {
                continue;
            }
            int bottom = top;
            for (Map.Entry<Group, Point> entry : JobGraphLayout.arrange(sizes, links, GRID).entrySet()) {
                Group group = entry.getKey();
                Point position = entry.getValue().getTranslated(2 * GRID, top);
                group.offsets.forEach((node, offset) -> positions.put(node, position.getTranslated(offset)));
                bottom = Math.max(bottom, position.y + group.size.height);
            }
            top = JobGraphLayout.roundUp(bottom, GRID) + 4 * GRID;
        }
        return positions;
    }

    private static Set<Group> reachableGroups(Collection<Group> groups, Map<Group, Set<Group>> successors,
            Section section) {
        Set<Group> visited = new HashSet<>();
        ArrayDeque<Group> pending = new ArrayDeque<>();
        groups.stream().filter(group -> group.section == section).forEach(pending::add);
        while (!pending.isEmpty()) {
            Group group = pending.remove();
            if ((group.section == Section.MAIN || group.section == section) && visited.add(group)) {
                pending.addAll(successors.getOrDefault(group, Set.of()));
            }
        }
        return visited;
    }
}
