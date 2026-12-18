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
package org.talend.designer.core.ui.action;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.resource.ImageDescriptor;
import org.talend.core.model.process.IProcess2;
import org.talend.designer.core.DesignerPlugin;
import org.talend.designer.core.i18n.Messages;
import org.talend.designer.core.ui.editor.AbstractTalendEditor;
import org.talend.designer.core.ui.editor.cmd.JobAutoLayoutCommand;

public final class JobAutoLayoutAction extends Action {

    private AbstractTalendEditor editor;

    public JobAutoLayoutAction() {
        super(Messages.getString("JobAutoLayoutAction.Label")); //$NON-NLS-1$
        setToolTipText(Messages.getString("JobAutoLayoutAction.Tooltip")); //$NON-NLS-1$
        setImageDescriptor(ImageDescriptor.createFromFile(DesignerPlugin.class, "/icons/job_auto_layout.png")); //$NON-NLS-1$
        setEnabled(false);
    }

    public void setEditor(AbstractTalendEditor editor) {
        this.editor = editor;
        IProcess2 process = editor == null ? null : editor.getProcess();
        setEnabled(process != null && !process.isReadOnly());
    }

    @Override
    public void run() {
        IProcess2 process = editor == null ? null : editor.getProcess();
        if (process != null && !process.isReadOnly()) {
            editor.getCommandStack().execute(new JobAutoLayoutCommand(process));
        }
    }
}
