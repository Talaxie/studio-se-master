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

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.draw2d.PositionConstants;
import org.eclipse.draw2d.geometry.Dimension;
import org.eclipse.draw2d.geometry.Insets;
import org.eclipse.draw2d.geometry.Point;
import org.eclipse.draw2d.graph.DirectedGraph;
import org.eclipse.draw2d.graph.DirectedGraphLayout;
import org.eclipse.draw2d.graph.Edge;
import org.eclipse.draw2d.graph.Node;

final class JobGraphLayout {

    record Link<T>(T source, T target, boolean primary) {
    }

    private JobGraphLayout() {
    }

    static <T> Map<T, Point> arrange(Map<T, Dimension> sizes, Collection<Link<T>> links, int grid) {
        DirectedGraph graph = new DirectedGraph();
        graph.setDirection(PositionConstants.EAST);
        graph.setDefaultPadding(new Insets(grid, 2 * grid, grid, 2 * grid));
        Map<T, Node> vertices = new LinkedHashMap<>();
        sizes.forEach((key, size) -> {
            Node vertex = new Node(key);
            vertex.setSize(new Dimension(roundUp(size.width, grid), roundUp(size.height, grid)));
            vertices.put(key, vertex);
            graph.nodes.add(vertex);
        });

        Map<Node, Map<Node, Edge>> edges = new LinkedHashMap<>();
        for (Link<T> link : links) {
            Node source = vertices.get(link.source());
            Node target = vertices.get(link.target());
            if (source == null || target == null || source == target) {
                continue;
            }
            Edge edge = edges.computeIfAbsent(source, key -> new LinkedHashMap<>()).computeIfAbsent(target, key -> {
                Edge newEdge = new Edge(source, target);
                graph.edges.add(newEdge);
                return newEdge;
            });
            if (link.primary()) {
                edge.weight = 4;
            }
        }

        new DirectedGraphLayout().visit(graph);
        Map<T, Point> positions = new LinkedHashMap<>();
        int left = vertices.values().stream().mapToInt(node -> node.x).min().orElse(0);
        int top = vertices.values().stream().mapToInt(node -> node.y).min().orElse(0);
        vertices.forEach((key, node) -> positions.put(key,
                new Point(roundUp(node.x - left, grid), roundUp(node.y - top, grid))));
        return positions;
    }

    static int roundUp(int value, int grid) {
        return -Math.floorDiv(-value, grid) * grid;
    }
}
