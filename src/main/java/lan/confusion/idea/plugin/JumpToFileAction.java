package lan.confusion.idea.plugin;

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.components.JBLabel;
import org.jetbrains.annotations.NotNull;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import javax.swing.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

/**
 * 在编辑器/标签页右键触发，依据 .idea/file_mapping.yaml 中的映射关系跳转到关联文件。
 *
 * <p>YAML 结构：每组包含 {@code source} 与 {@code targets}，组内所有文件相互可达
 * （含 target 之间互跳、从 target 跳回 source）。一个文件若指向多个目标，会弹窗选择。
 */
public class JumpToFileAction extends AnAction {

    private static final String CONFIG_REL_PATH = ".idea/file_mapping.yaml";

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        VirtualFile current = e.getData(CommonDataKeys.VIRTUAL_FILE);
        if (project == null || current == null) {
            return;
        }

        Map<String, Set<String>> graph = loadMappingGraph(project);
        Set<String> targets = graph.getOrDefault(normalize(current.getPath()), Set.of());

        if (targets.isEmpty()) {
            Messages.showInfoMessage(project, "当前文件未在 " + CONFIG_REL_PATH + " 中配置跳转关系。", "文件跳转");
            return;
        }

        // 仅保留实际存在的目标文件
        List<VirtualFile> candidates = new ArrayList<>();
        for (String p : targets) {
            VirtualFile vf = LocalFileSystem.getInstance().findFileByPath(p);
            if (vf != null && vf.exists()) {
                candidates.add(vf);
            }
        }
        if (candidates.isEmpty()) {
            Messages.showWarningDialog(project, "配置的跳转目标均不存在（可能路径已失效）", "文件跳转");
            return;
        }
        if (candidates.size() == 1) {
            openFile(project, candidates.get(0));
            return;
        }

        JBPopupFactory.getInstance()
                .createPopupChooserBuilder(candidates)
                .setTitle("选择跳转目标")
                .setItemChosenCallback(vf -> openFile(project, vf))
                .setRenderer((JList<? extends VirtualFile> list, VirtualFile value,
                              int index, boolean selected, boolean hasFocus) -> {
                    JBLabel label = new JBLabel(displayPath(project, value));
                    label.setToolTipText(value.getPath());
                    return label;
                })
                .createPopup()
                .showInBestPositionFor(e.getDataContext());
    }

    private static void openFile(Project project, VirtualFile vf) {
        FileEditorManager.getInstance(project).openFile(vf, true);
    }

    private static Map<String, Set<String>> loadMappingGraph(Project project) {
        Map<String, Set<String>> graph = new LinkedHashMap<>();
        String base = project.getBasePath();
        if (base == null) {
            return graph;
        }
        File yaml = new File(base, CONFIG_REL_PATH);
        if (!yaml.isFile()) {
            return graph;
        }
        Object root;
        try {
            String content = Files.readString(yaml.toPath());
            // 使用 SafeConstructor：只构造标准 JDK 类型（LinkedHashMap/ArrayList/String），
            root = new Yaml(new SafeConstructor(new LoaderOptions())).load(content);
        } catch (IOException ignored) {
            // 读取失败时返回空的图，不阻塞动作
            return graph;
        }
        if (!(root instanceof Map)) {
            return graph;
        }
        Object mappings = ((Map<?, ?>) root).get("mappings");
        if (!(mappings instanceof List)) {
            return graph;
        }
        for (Object entryObj : (List<?>) mappings) {
            if (!(entryObj instanceof Map<?, ?> entry)) {
                continue;
            }
            Object sourceObj = entry.get("source");
            Object targetsObj = entry.get("targets");
            if (!(sourceObj instanceof String) || !(targetsObj instanceof List)) {
                continue;
            }
            Set<String> group = new LinkedHashSet<>();
            group.add(normalize(new File(base, (String) sourceObj).getPath()));
            for (Object t : (List<?>) targetsObj) {
                if (t instanceof String) {
                    group.add(normalize(new File(base, (String) t).getPath()));
                }
            }
            // 组内全连接：任意两个文件可相互跳转
            for (String a : group) {
                Set<String> rel = graph.computeIfAbsent(a, k -> new LinkedHashSet<>());
                for (String b : group) {
                    if (!a.equals(b)) {
                        rel.add(b);
                    }
                }
            }
        }
        return graph;
    }

    /**
     * 统一路径分隔符为 /，便于与 VirtualFile.getPath() 比较（Windows 下避免 \ 不一致）。
     */
    private static String normalize(String p) {
        return p.replace('\\', '/');
    }

    /**
     * 相对项目根目录的路径，用于在弹窗中展示完整相对路径；无法相对化时退回绝对路径。
     */
    private static String displayPath(Project project, VirtualFile vf) {
        String path = normalize(vf.getPath());
        String base = project.getBasePath();
        if (base != null) {
            String prefix = normalize(base) + "/";
            if (path.startsWith(prefix)) {
                return path.substring(prefix.length());
            }
        }
        return path;
    }
}
