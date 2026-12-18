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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.draw2d.geometry.Point;
import org.eclipse.draw2d.geometry.Rectangle;
import org.eclipse.gef.EditPart;
import org.eclipse.gef.GraphicalViewer;
import org.eclipse.gef.commands.Command;
import org.eclipse.ui.PlatformUI;
import org.talend.core.ui.process.IGraphicalNode;
import org.talend.designer.core.i18n.Messages;
import org.talend.designer.core.ui.AbstractMultiPageTalendEditor;
import org.talend.designer.core.ui.editor.jobletcontainer.AbstractJobletContainer;
import org.talend.designer.core.ui.editor.nodecontainer.NodeContainer;
import org.talend.designer.core.ui.editor.nodes.Node;
import org.talend.designer.core.ui.editor.subjobcontainer.SubjobContainer;

/**
 * Move a given node to another location. <br/>
 *
 * $Id$
 *
 */
public class MoveNodeCommand extends Command {

    private Node node;

    private Point newPos;

    private Point oldPos;

    private Collection<Node> currentSelection;

    /**
     * Move the given node to another location.
     *
     * @param node
     * @param newPos
     */
    public MoveNodeCommand(Node node, Point newPos) {
        this(node, newPos, getCurrentSelection());
    }

    MoveNodeCommand(Node node, Point newPos, Collection<Node> movingNodes) {
        this.node = node;
        this.newPos = newPos;
        this.currentSelection = movingNodes;
        setLabel(Messages.getString("MoveNodeCommand.Label")); //$NON-NLS-1$
    }

    @SuppressWarnings("unchecked")//$NON-NLS-1$
    @Override
    public boolean canExecute() {
        Rectangle movingRect = new Rectangle(newPos, node.getSize());
        for (IGraphicalNode currentNode : (List<IGraphicalNode>) node.getProcess().getGraphicalNodes()) {
            Rectangle currentRect = new Rectangle(currentNode.getLocation(), currentNode.getSize());
            if ((currentRect.intersects(movingRect)) && (!currentSelection.contains(currentNode))) {
                return false;
            }
        }
        return true;
    }

    private static List<Node> getCurrentSelection() {
        List<Node> currentSelection = new ArrayList<Node>();
        AbstractMultiPageTalendEditor multiPageTalendEditor = (AbstractMultiPageTalendEditor) PlatformUI.getWorkbench()
                .getActiveWorkbenchWindow().getActivePage().getActiveEditor();
        GraphicalViewer viewer = multiPageTalendEditor.getTalendEditor().getViewer();
        for (EditPart editPart : (List<EditPart>) viewer.getSelectedEditParts()) {
            if (editPart.getModel() instanceof Node) {
                currentSelection.add((Node) editPart.getModel());
            }
        }
        return currentSelection;
    }

    public void execute() {
        oldPos = this.node.getLocation();
        redo();
    }

    public void undo() {
        this.node.setLocation(oldPos);
        moveJobletNodes(node, newPos);
        saveSubPoint(node, oldPos);
    }

    public void redo() {
        this.node.setLocation(newPos);
        moveJobletNodes(node, oldPos);
        saveSubPoint(node, newPos);
    }

    private void moveJobletNodes(Node jobletNode, Point oldPos) {
        if (jobletNode.isJoblet()) {
            NodeContainer nodeContainer = jobletNode.getNodeContainer();
            if (nodeContainer instanceof AbstractJobletContainer) {
                ((AbstractJobletContainer) nodeContainer).transferLocation(oldPos);
            }
        }
    }

    private void saveSubPoint(Node node, Point newPos) {
        SubjobContainer sc = node.getNodeContainer().getSubjobContainer();
        if (sc != null) {
            sc.savePoint(node, newPos);
        }
    }
}
