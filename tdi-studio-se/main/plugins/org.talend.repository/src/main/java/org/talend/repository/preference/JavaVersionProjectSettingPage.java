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
package org.talend.repository.preference;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.List;
import java.util.stream.Stream;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.talend.commons.exception.ExceptionHandler;
import org.talend.commons.ui.runtime.image.EImage;
import org.talend.commons.ui.runtime.image.ImageProvider;
import org.talend.commons.utils.generation.JavaUtils;
import org.talend.core.runtime.CoreRuntimePlugin;
import org.talend.core.runtime.projectsetting.AbstractProjectSettingPage;
import org.talend.core.runtime.util.ModuleAccessHelper;
import org.talend.designer.maven.tools.AggregatorPomsHelper;
import org.talend.repository.i18n.Messages;
import org.talend.repository.ui.ERepositoryImages;

public class JavaVersionProjectSettingPage extends AbstractProjectSettingPage {

    private static final String LINK_FIX = "https://document-link.us.cloud.talend.com/ig_compatible_java_environments?version=80&lang=en&env=prd";

    private static final Color COLOR_LIGHT_SALMON = new Color(253, 229, 217);

    private static final Image IMG_WARN = ImageProvider.getImage(EImage.WARNING_SMALL);

    private Combo javaVersionCombo;

    private Combo routinesVersionCombo;

    private Label routinesCompatibility;

    private String javaVersion;

    private Button accessCheckbox;

    private Label accessConfigLabel;

    private CTabFolder tabFolder;

    private StyledText defaultText;

    private StyledText customText;

    public JavaVersionProjectSettingPage() {
        noDefaultAndApplyButton();
    }

    @Override
    protected String getPreferenceName() {
        return CoreRuntimePlugin.PLUGIN_ID;
    }

    @Override
    protected void createFieldEditors() {
        javaVersion = JavaUtils.getProjectJavaVersion();
        if (javaVersion == null) {
            javaVersion = JavaUtils.DEFAULT_VERSION;
            JavaUtils.updateProjectJavaVersion(javaVersion);
        }
        Composite parent = getFieldEditorParent();
        parent.setLayout(new GridLayout(2, true));
        parent.setLayoutData(new GridData(GridData.FILL_BOTH));
        createCompilerSettings(parent);

        accessCheckbox = new Button(parent, SWT.CHECK);
        accessCheckbox.setText(Messages.getString("JavaVersionProjectSettingPage.internalAccessLabel")); //$NON-NLS-1$
        boolean selected = getPreferenceStore().getBoolean(JavaUtils.ALLOW_JAVA_INTERNAL_ACCESS);
        accessCheckbox.setSelection(selected);
        GridData checkboxData = new GridData(GridData.BEGINNING, GridData.CENTER, false, false, 2, 1);
        accessCheckbox.setLayoutData(checkboxData);
        accessCheckbox.addSelectionListener(SelectionListener.widgetSelectedAdapter((e) -> {
            boolean selection = accessCheckbox.getSelection();
            accessConfigLabel.setVisible(selection);
            tabFolder.setVisible(accessCheckbox.getSelection());
        }));

        Composite warnComp = new Composite(parent, SWT.NONE);
        warnComp.setLayout(new GridLayout(2, false));
        warnComp.setBackground(COLOR_LIGHT_SALMON);
        GridData warnCompositeData = new GridData(GridData.BEGINNING, GridData.CENTER, true, false, 2, 1);
        warnComp.setLayoutData(warnCompositeData);

        CLabel accessWarnLabel = new CLabel(warnComp, SWT.NONE);
        accessWarnLabel.setText(Messages.getString("JavaVersionProjectSettingPage.internalAccessWarningLabel"));//$NON-NLS-1$
        accessWarnLabel.setImage(IMG_WARN);
        accessWarnLabel.setBackground(warnComp.getBackground());
        GridData warnLabelData = new GridData(GridData.BEGINNING, GridData.CENTER, true, false, 2, 1);
        accessWarnLabel.setLayoutData(warnLabelData);

        Link accessWarnLink = new Link(warnComp, SWT.WRAP);
        accessWarnLink.setText(Messages.getString("JavaVersionProjectSettingPage.internalAccessWarningLink"));//$NON-NLS-1$
        accessWarnLink.setBackground(warnComp.getBackground());
        GridData linkData = new GridData(GridData.BEGINNING, GridData.CENTER, false, false);
        linkData.horizontalIndent = IMG_WARN.getBounds().width * 3 / 2;
        accessWarnLink.setLayoutData(linkData);
        accessWarnLink.addSelectionListener(SelectionListener.widgetSelectedAdapter((e) -> Program.launch(LINK_FIX)));

        FontData[] fontData = accessWarnLink.getFont().getFontData();
        Stream.of(fontData).forEach(data -> data.setStyle(SWT.BOLD));
        Font boldFont = new Font(accessWarnLink.getDisplay(), fontData);
        accessWarnLink.setFont(boldFont);
        boldFont.dispose();

        Label linkLabel = new Label(warnComp, SWT.NONE);
        linkLabel.setImage(ImageProvider.getImage(ERepositoryImages.EXPORT_PROJECTS_ACTION));
        linkLabel.setBackground(warnComp.getBackground());
        GridData linkLabelData = new GridData(GridData.BEGINNING, GridData.CENTER, true, false);
        linkLabel.setLayoutData(linkLabelData);

        accessConfigLabel = new Label(parent, SWT.NONE);
        accessConfigLabel.setText(Messages.getString("JavaVersionProjectSettingPage.accessSettingLabel")); //$NON-NLS-1$
        accessConfigLabel.setVisible(accessCheckbox.getSelection());
        GridData scriptLabelData = new GridData(GridData.BEGINNING, GridData.CENTER, false, false, 2, 1);
        accessConfigLabel.setLayoutData(scriptLabelData);

        createTabArea(parent);
    }

    private void createCompilerSettings(Composite parent) {
        Group jobs = createCompilerGroup(parent, "JavaVersionProjectSettingPage.jobsGroup"); //$NON-NLS-1$
        javaVersionCombo = createCompilerCombo(jobs, JavaUtils.JOB_JAVA_VERSIONS);
        javaVersionCombo.select(JavaUtils.JOB_JAVA_VERSIONS.indexOf(javaVersion));
        if (javaVersionCombo.getSelectionIndex() < 0) {
            Label legacyTarget = new Label(jobs, SWT.WRAP);
            legacyTarget.setText(Messages.getString("JavaVersionProjectSettingPage.legacyJobTarget", //$NON-NLS-1$
                    JavaUtils.getJavaRelease(javaVersion)));
            GridData legacyData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
            legacyData.widthHint = 420;
            legacyTarget.setLayoutData(legacyData);
            javaVersionCombo.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
                legacyTarget.setVisible(false);
                legacyData.exclude = true;
                jobs.requestLayout();
            }));
        }

        Group routines = createCompilerGroup(parent, "JavaVersionProjectSettingPage.routinesGroup"); //$NON-NLS-1$
        routinesVersionCombo = createCompilerCombo(routines, JavaUtils.AVAILABLE_VERSIONS);
        routinesVersionCombo.add(Messages.getString("JavaVersionProjectSettingPage.routinesVersionInherit"), 0); //$NON-NLS-1$

        String routinesVersion = getPreferenceStore().getString(JavaUtils.ROUTINES_JAVA_VERSION_KEY);
        routinesVersionCombo.select(JavaUtils.AVAILABLE_VERSIONS.indexOf(routinesVersion) + 1);

        routinesCompatibility = new Label(routines, SWT.WRAP);
        GridData compatibilityData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
        compatibilityData.widthHint = 420;
        routinesCompatibility.setLayoutData(compatibilityData);

        SelectionListener listener = SelectionListener.widgetSelectedAdapter(e -> updateRoutinesCompatibility());
        javaVersionCombo.addSelectionListener(listener);
        routinesVersionCombo.addSelectionListener(listener);
        updateRoutinesCompatibility();
    }

    private Group createCompilerGroup(Composite parent, String titleKey) {
        Group group = new Group(parent, SWT.NONE);
        group.setText(Messages.getString(titleKey));
        group.setLayout(new GridLayout(2, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 2, 1));
        return group;
    }

    private Combo createCompilerCombo(Composite parent, List<String> versions) {
        Label label = new Label(parent, SWT.NONE);
        label.setText(Messages.getString("JavaVersionProjectSettingPage.compilerLevel")); //$NON-NLS-1$
        Combo combo = new Combo(parent, SWT.READ_ONLY);
        combo.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
        for (String version : versions) {
            combo.add(Messages.getString("JavaVersionProjectSettingPage.javaRelease", JavaUtils.getJavaRelease(version))); //$NON-NLS-1$
        }
        return combo;
    }

    private String getSelectedJobVersion() {
        int selection = javaVersionCombo.getSelectionIndex();
        return selection < 0 ? javaVersion : JavaUtils.JOB_JAVA_VERSIONS.get(selection);
    }

    private String getSelectedRoutinesVersion() {
        int selection = routinesVersionCombo.getSelectionIndex();
        return selection <= 0 ? "" : JavaUtils.AVAILABLE_VERSIONS.get(selection - 1); //$NON-NLS-1$
    }

    private void updateRoutinesCompatibility() {
        int jobRelease = JavaUtils.getJavaRelease(getSelectedJobVersion());
        String routinesVersion = getSelectedRoutinesVersion();
        int routinesRelease = routinesVersion.isEmpty() ? jobRelease : JavaUtils.getJavaRelease(routinesVersion);
        String messageKey = routinesRelease <= jobRelease ? "JavaVersionProjectSettingPage.routinesCompatible" //$NON-NLS-1$
                : "JavaVersionProjectSettingPage.routinesRequireNewerTarget"; //$NON-NLS-1$
        routinesCompatibility.setText(Messages.getString(messageKey, routinesRelease, jobRelease));
        routinesCompatibility.requestLayout();
    }

    private void createTabArea(Composite parent) {
        tabFolder = new CTabFolder(parent, SWT.BORDER);
        // tabFolder.setTabPosition(SWT.BOTTOM);
        tabFolder.setSimple(false);

        GridData data = new GridData(GridData.FILL, GridData.FILL, true, true, 2, 1);
        tabFolder.setLayoutData(data);
        data.heightHint = 280;
        data.minimumHeight = 280;
        data.widthHint = 500;
        data.minimumWidth = 500;
        tabFolder.setVisible(accessCheckbox.getSelection());
        tabFolder.setBorderVisible(accessCheckbox.getSelection());

        CTabItem defaultTabItem = new CTabItem(tabFolder, SWT.NULL);
        defaultTabItem.setText(Messages.getString("JavaVersionProjectSettingPage.defaultSettingTabLabel")); //$NON-NLS-1$
        CTabItem customTabItem = new CTabItem(tabFolder, SWT.NULL);
        customTabItem.setText(Messages.getString("JavaVersionProjectSettingPage.customSettingTabLabel")); //$NON-NLS-1$

        tabFolder.setSelection(defaultTabItem);

        int style = SWT.MULTI | SWT.BORDER | SWT.H_SCROLL | SWT.V_SCROLL;
        defaultText = new StyledText(tabFolder, style);
        defaultText.setText(getDefaultSettings());
        defaultText.setBackground(new Color(null, 233, 233, 233));
        defaultText.setEditable(false);
        defaultTabItem.setControl(defaultText);

        customText = new StyledText(tabFolder, style);
        customText.setText(getCustomSettings());
        customTabItem.setControl(customText);
    }

    private String getDefaultSettings() {
        String content = ""; //$NON-NLS-1$
        try {
            content = IOUtils.toString(ModuleAccessHelper.getConfigFileURL().toURI(), "UTF-8"); //$NON-NLS-1$
        } catch (URISyntaxException | IOException e) {
            ExceptionHandler.process(e);
        }
        return content;
    }

    private String getCustomSettings() {
        String content = getPreferenceStore().getString(JavaUtils.CUSTOM_ACCESS_SETTINGS);
        if (StringUtils.isBlank(content)) {
            StringBuilder builder = new StringBuilder();
            builder.append("\n");//$NON-NLS-1$
            builder.append("# Setup Java internal modules for your custom components,\n");//$NON-NLS-1$
            builder.append("# Settings will be applied to Jobs which use these components.\n");//$NON-NLS-1$
            builder.append("#tSnowflakeConnection=java.base/java.nio\n");//$NON-NLS-1$
            builder.append("\n");//$NON-NLS-1$
            builder.append("# Setup global Java internal modules,\n");//$NON-NLS-1$
            builder.append("# Settings will be applied to all Jobs.\n");//$NON-NLS-1$
            builder.append("#GLOBAL=java.base/java.lang,java.base/java.io\n");//$NON-NLS-1$
            content = builder.toString();
        }
        return content;
    }

    @Override
    public boolean performOk() {
        if (javaVersionCombo == null) {
            return true;
        }
        String newVersion = getSelectedJobVersion();
        String previousRoutinesVersion = JavaUtils.getRoutinesJavaVersion(null);
        String newRoutinesVersion = getSelectedRoutinesVersion();
        CoreRuntimePlugin.getInstance().getProjectPreferenceManager()
                .setValue(JavaUtils.ROUTINES_JAVA_VERSION_KEY, newRoutinesVersion);
        CoreRuntimePlugin.getInstance().getProjectPreferenceManager().save();
        if (!newVersion.equals(javaVersion)) {
            JavaUtils.updateProjectJavaVersion(newVersion);
        }
        getPreferenceStore().setValue(JavaUtils.ALLOW_JAVA_INTERNAL_ACCESS, accessCheckbox.getSelection());
        String customContent = customText.getText();
        if (StringUtils.isNotBlank(customContent)) {
            if (!customContent.startsWith("\n") && !customContent.startsWith("\r\n")) { //$NON-NLS-1$ //$NON-NLS-2$
                customContent = "\n" + customContent; //$NON-NLS-1$
            }
            getPreferenceStore().setValue(JavaUtils.CUSTOM_ACCESS_SETTINGS, customContent);
            ModuleAccessHelper.reset();
        }
        boolean saved = super.performOk();
        if (saved && !previousRoutinesVersion.equals(JavaUtils.getRoutinesJavaVersion(null))) {
            AggregatorPomsHelper.rebuildRoutines();
        }
        return saved;
    }

}
