// ============================================================================
//
// Copyright (C) 2006-2021 Talend Inc. - www.talend.com
//
// This source code is available under agreement available at
// %InstallDIR%\features\org.talend.rcp.branding.%PRODUCTNAME%\%PRODUCTNAME%license.txt
//
// You should have received a copy of the agreement
// along with this program; if not, write to Talend SA
// 9 rue Pages 92150 Suresnes, France
//
// ============================================================================
package org.talend.designer.maven.template;

import static org.junit.Assert.assertEquals;

import org.apache.maven.model.Model;
import org.apache.maven.model.Plugin;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jdt.core.JavaCore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.talend.commons.utils.generation.JavaUtils;
import org.talend.core.runtime.CoreRuntimePlugin;
import org.talend.core.runtime.projectsetting.ProjectPreferenceManager;

public class MavenTemplateManagerTest {

    private String originalCompliance;

    private ProjectPreferenceManager manager;

    @Before
    public void setUp() throws Exception {
        IEclipsePreferences eclipsePreferences = InstanceScope.INSTANCE.getNode(JavaCore.PLUGIN_ID);
        originalCompliance = eclipsePreferences.get(JavaCore.COMPILER_COMPLIANCE, JavaCore.VERSION_1_8);
        manager = CoreRuntimePlugin.getInstance().getProjectPreferenceManager();
    }

    @Test
    public void testSetJavaVersionForModel() {
        manager.setValue(JavaUtils.PROJECT_JAVA_VERSION_KEY, JavaCore.VERSION_1_7);
        Model model = MavenTemplateManager.getCodeProjectTemplateModel(null);
        validateResult(model, JavaCore.VERSION_1_7);

        manager.setValue(JavaUtils.PROJECT_JAVA_VERSION_KEY, "");
        model = MavenTemplateManager.getCodeProjectTemplateModel(null);
        validateResult(model, JavaCore.VERSION_1_8);

        manager.setValue(JavaUtils.PROJECT_JAVA_VERSION_KEY, JavaCore.VERSION_17);
        model = MavenTemplateManager.getCodeProjectTemplateModel(null);
        validateResult(model, JavaCore.VERSION_17);

        manager.setValue(JavaUtils.PROJECT_JAVA_VERSION_KEY, JavaCore.VERSION_21);
        model = MavenTemplateManager.getCodeProjectTemplateModel(null);
        validateResult(model, JavaCore.VERSION_21);
    }

    @Test
    public void testRoutinesJavaVersionOverridesProjectCompiler() {
        String projectName = manager.getProject().getName();
        String originalProjectVersion = manager.getValue(JavaUtils.PROJECT_JAVA_VERSION_KEY);
        String originalRoutinesVersion = manager.getValue(JavaUtils.ROUTINES_JAVA_VERSION_KEY);
        try {
            manager.setValue(JavaUtils.PROJECT_JAVA_VERSION_KEY, JavaCore.VERSION_17);
            manager.setValue(JavaUtils.ROUTINES_JAVA_VERSION_KEY, "");
            Model model = MavenTemplateManager.getRoutinesTempalteModel(projectName);
            assertRoutinesCompiler(model, "17", JavaCore.VERSION_17);

            manager.setValue(JavaUtils.ROUTINES_JAVA_VERSION_KEY, JavaCore.VERSION_1_8);
            model = MavenTemplateManager.getRoutinesTempalteModel(projectName);
            assertRoutinesCompiler(model, "8", JavaCore.VERSION_1_8);

            manager.setValue(JavaUtils.PROJECT_JAVA_VERSION_KEY, JavaCore.VERSION_1_8);
            manager.setValue(JavaUtils.ROUTINES_JAVA_VERSION_KEY, "");
            model = MavenTemplateManager.getRoutinesTempalteModel(projectName);
            assertRoutinesCompiler(model, "8", JavaCore.VERSION_1_8);
        } finally {
            manager.setValue(JavaUtils.PROJECT_JAVA_VERSION_KEY, originalProjectVersion);
            manager.setValue(JavaUtils.ROUTINES_JAVA_VERSION_KEY, originalRoutinesVersion);
        }
    }

    private void assertRoutinesCompiler(Model model, String release, String level) {
        Plugin compiler = model.getBuild().getPluginsAsMap().get("org.apache.maven.plugins:maven-compiler-plugin");
        Xpp3Dom config = (Xpp3Dom) compiler.getConfiguration();
        assertEquals(release, config.getChild("release").getValue());
        assertEquals(level, config.getChild("source").getValue());
        assertEquals(level, config.getChild("target").getValue());
    }

    private void validateResult(Model model, String expectedValue) {
        Plugin plugin = model.getBuild().getPluginManagement().getPluginsAsMap()
                .get("org.apache.maven.plugins:maven-compiler-plugin"); //$NON-NLS-1$
        Object object = plugin.getConfiguration();
        if (object instanceof Xpp3Dom) {
            Xpp3Dom configNode = (Xpp3Dom) object;
            Xpp3Dom releaseNode = configNode.getChild("release"); //$NON-NLS-1$
            Xpp3Dom sourceNode = configNode.getChild("source"); //$NON-NLS-1$
            Xpp3Dom targetNode = configNode.getChild("target"); //$NON-NLS-1$
            String expectedRelease = expectedValue.startsWith("1.") ? expectedValue.substring(2) : expectedValue; //$NON-NLS-1$
            assertEquals(expectedRelease, releaseNode.getValue());
            assertEquals(expectedValue, sourceNode.getValue());
            assertEquals(expectedValue, targetNode.getValue());
        }
    }

    @After
    public void tearDown() throws Exception {
        JavaUtils.updateProjectJavaVersion(originalCompliance);
    }

}
