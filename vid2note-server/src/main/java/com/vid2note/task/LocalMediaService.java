package com.vid2note.task;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.exception.BizException;
import com.vid2note.config.PortableCapabilities;
import com.vid2note.file.UploadService;
import com.vid2note.task.dto.TaskVO;
import com.vid2note.user.SettingsService;
import com.vid2note.user.UserSetting;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 本地媒体库（2026-10-25）：引用模式建任务——不复制文件，任务的 source 产物直接登记
 * 宿主机磁盘上（容器内只读挂载）的原文件路径。
 * compose 把宿主 D:\ 只读挂载到 /mnt/d；「挂载目录」设置（user_setting.local_media_roots，
 * 默认 D:\Videos）只决定媒体库可浏览/可引用的范围，改设置即时生效、无需重建容器。
 */
@Service
public class LocalMediaService {

    /** 宿主盘符（小写）→ 容器内挂载点；docker-compose.yml 加挂其他盘时同步扩展这里 */
    private static final Map<String, String> DRIVE_MOUNTS = Map.of("d", "/mnt/d");

    /** 设置为空时的默认媒体库目录 */
    public static final String DEFAULT_ROOT = "D:\\Videos";

    /** 单次引入上限（防误选整目录全量建任务；2026-11-08 用户要求放宽 50→200，任务入队不占并发） */
    private static final int IMPORT_MAX = 200;

    /** 整文件夹引入上限（2026-11-08：明确意图的批量，比逐个勾选放宽；超出报错带总数提示分批；500 对齐工作台全量加载上限的一半量级） */
    private static final int FOLDER_IMPORT_MAX = 500;

    private static final Pattern WIN_PATH = Pattern.compile("^([A-Za-z]):(?:[\\\\/]+(.*))?$");

    private final SettingsService settingsService;
    private final TaskService taskService;
    private final TaskGroupService taskGroupService;
    /** 便携版（Windows 原生进程）直接用本机 Windows 路径，不走容器 /mnt/d 映射 */
    private final boolean portable;

    public LocalMediaService(SettingsService settingsService, TaskService taskService, TaskGroupService taskGroupService,
                             PortableCapabilities caps) {
        this.settingsService = settingsService;
        this.taskService = taskService;
        this.taskGroupService = taskGroupService;
        this.portable = caps.isPortable();
    }

    public record MediaEntry(String name, String path, Long size) {
    }

    public record MediaListVO(List<String> roots, String current, String parent,
                              List<MediaEntry> dirs, List<MediaEntry> files) {
    }

    public record ImportReq(List<String> paths, Long templateId, Long groupId) {
    }

    /** 整文件夹引入请求：dir=Windows 目录路径（须在媒体库目录内） */
    public record FolderImportReq(String dir, Long templateId, Long groupId) {
    }

    /** 整文件夹扫描结果（确认弹窗用） */
    public record FolderScanVO(String dirName, int total) {
    }

    /** 配置的媒体库根目录（换行分隔；空=默认 D:\Videos） */
    public List<String> roots(long userId) {
        UserSetting s = settingsService.loadSetting(userId);
        String raw = s == null ? null : s.getLocalMediaRoots();
        if (raw == null || raw.isBlank()) {
            return List.of(DEFAULT_ROOT);
        }
        return java.util.Arrays.stream(raw.split("\\r?\\n"))
                .map(String::trim).filter(l -> !l.isEmpty()).toList();
    }

    // ================= 浏览 =================

    public MediaListVO list(long userId, String dir) {
        List<String> roots = roots(userId);
        String current = dir == null || dir.isBlank() ? roots.get(0) : dir.trim();
        Path cur = mustAllowedDir(userId, current);

        List<MediaEntry> dirs = new ArrayList<>();
        List<MediaEntry> files = new ArrayList<>();
        try (Stream<Path> st = Files.list(cur)) {
            st.forEach(p -> {
                String name = p.getFileName().toString();
                if (name.startsWith(".")) {
                    return;
                }
                if (Files.isDirectory(p)) {
                    dirs.add(new MediaEntry(name, windowsOf(p), null));
                } else if (Files.isRegularFile(p)
                        && UploadService.ALLOWED_EXT.contains(extOf(name))) {
                    try {
                        files.add(new MediaEntry(name, windowsOf(p), Files.size(p)));
                    } catch (IOException ignored) {
                        files.add(new MediaEntry(name, windowsOf(p), null));
                    }
                }
            });
        } catch (IOException e) {
            throw new BizException("读取目录失败：" + current);
        }
        Comparator<MediaEntry> byName = (a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.name(), b.name());
        dirs.sort(byName);
        files.sort(byName);

        // 上一级：仅在仍位于某个根目录范围内时提供（根目录本身不给上一级）
        String parent = null;
        Path up = cur.getParent();
        if (up != null) {
            for (Path r : mappedRootsOrThrow(userId)) {
                if (up.equals(r) || up.startsWith(r)) {
                    parent = windowsOf(up);
                    break;
                }
            }
        }
        return new MediaListVO(roots, current, parent, dirs, files);
    }

    // ================= 引用建任务 =================

    /** 批量引入：先整体校验（任一路径非法则全部不建），再逐个创建引用任务（PENDING 入队，同款排队） */
    public List<TaskVO> importTasks(LoginUser user, ImportReq req) {
        List<String> paths = req.paths();
        if (paths == null || paths.isEmpty()) {
            throw new BizException("请选择要引入的文件");
        }
        if (paths.size() > IMPORT_MAX) {
            throw new BizException("单次最多引入 " + IMPORT_MAX + " 个文件");
        }
        LinkedHashSet<String> uniq = new LinkedHashSet<>();
        paths.stream().map(String::trim).filter(p -> !p.isEmpty()).forEach(uniq::add);

        List<Path> containers = new ArrayList<>();
        for (String p : uniq) {
            containers.add(mustAllowedFile(user.id(), p));
        }
        List<TaskVO> out = new ArrayList<>();
        for (String p : uniq) {
            out.add(taskService.createLocalRefTask(user, p, containers.remove(0),
                    req.templateId(), req.groupId()));
        }
        return out;
    }

    // ================= 整文件夹引入（2026-11-08：目录=分组，子目录=子分组） =================

    /** 递归扫描目录（含子目录）的音视频文件数：引入整个文件夹前的确认弹窗 */
    public FolderScanVO scanFolder(long userId, String dir) {
        Path root = mustAllowedDir(userId, dir);
        String dirName = root.getFileName() != null ? root.getFileName().toString()
                : (windowsOf(root) != null ? windowsOf(root) : dir);
        return new FolderScanVO(dirName, collectMediaRecursive(root).size());
    }

    /**
     * 引入整个文件夹：所选目录建为分组、子目录建为子分组（TaskService.ensureFolderGroups：
     * 同父层同名复用=重复引入增量并入，异层撞名自动加后缀），文件引用建任务归入对应分组（组尾追加=组内按名排序）。
     */
    public List<TaskVO> importFolder(LoginUser user, FolderImportReq req) {
        if (req.dir() == null || req.dir().isBlank()) {
            throw new BizException("请选择要引入的文件夹");
        }
        Path root = mustAllowedDir(user.id(), req.dir().trim());
        List<Path> files = collectMediaRecursive(root);
        if (files.isEmpty()) {
            throw new BizException("该文件夹（含子目录）下没有音视频文件");
        }
        if (files.size() > FOLDER_IMPORT_MAX) {
            throw new BizException("该文件夹（含子目录）共有 " + files.size()
                    + " 个音视频文件，单次最多引入 " + FOLDER_IMPORT_MAX + " 个，请进入子文件夹分批引入");
        }
        String rootName = root.getFileName() != null ? root.getFileName().toString() : "本地文件夹";

        // 文件所在目录的分组路径（含所选目录本身这一层），建组树
        LinkedHashSet<String> folderPaths = new LinkedHashSet<>();
        Map<Path, String> fileKey = new LinkedHashMap<>();
        for (Path f : files) {
            String key = folderKeyOf(root, rootName, f);
            folderPaths.add(key);
            fileKey.put(f, key);
        }
        LinkedHashMap<String, Long> groupIds =
                taskGroupService.ensureFolderGroups(user, req.groupId(), folderPaths);

        List<TaskVO> out = new ArrayList<>();
        for (Path f : files) {
            String win = windowsOf(f);
            if (win == null) {
                continue; // 理论不可达（walk 自允许目录内），防御
            }
            out.add(taskService.createLocalRefTask(user, win, f, req.templateId(),
                    groupIds.get(fileKey.get(f))));
        }
        return out;
    }

    /** 文件的分组路径键：根目录名 + 相对父目录（如「剧S1/S2」；根直属文件=根目录名） */
    private static String folderKeyOf(Path root, String rootName, Path file) {
        Path parent = root.relativize(file).getParent();
        if (parent == null) {
            return rootName;
        }
        String rest = parent.toString().replace('\\', '/');
        return rootName + "/" + rest;
    }

    /** 递归收集目录（含子目录）下支持的音视频文件：跳过 . 开头的文件/目录，按全路径名排序（组内顺序=创建顺序=名序） */
    private List<Path> collectMediaRecursive(Path root) {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> st = Files.walk(root)) {
            st.forEach(p -> {
                String name = p.getFileName() == null ? "" : p.getFileName().toString();
                if (!Files.isRegularFile(p) || !UploadService.ALLOWED_EXT.contains(extOf(name))) {
                    return;
                }
                // 点前缀检查对照相对根的每一段：walk 会走进 . 开头目录，只查文件名本身会漏
                for (Path seg : root.relativize(p)) {
                    if (seg.toString().startsWith(".")) {
                        return;
                    }
                }
                out.add(p);
            });
        } catch (IOException e) {
            throw new BizException("读取目录失败：" + root);
        }
        out.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.toString(), b.toString()));
        return out;
    }

    // ================= 路径映射与校验 =================

    /** Windows 路径 → 运行时可访问路径；盘符未挂载或格式非法返回 null（含 .. 穿越 → null） */
    private Path toContainer(String windowsPath) {
        Matcher m = WIN_PATH.matcher(windowsPath);
        if (!m.matches()) {
            return null;
        }
        String rest = m.group(2);
        if (rest != null && rest.contains("..")) {
            return null;
        }
        if (portable) {
            // 便携版直接运行在 Windows 上：原生路径即可，不再映射 /mnt/<drive>
            try {
                return Path.of(windowsPath).toAbsolutePath().normalize();
            } catch (Exception e) { /* 非本机 Windows 路径返回 null */
                return null;
            }
        }
        String mount = DRIVE_MOUNTS.get(m.group(1).toLowerCase());
        if (mount == null) {
            return null;
        }
        Path mountRoot = Path.of(mount);
        if (rest == null || rest.isBlank()) {
            return mountRoot;
        }
        return mountRoot.resolve(rest.replace('\\', '/')).normalize();
    }

    /** 容器内路径 → Windows 路径（供目录项返回给前端；不在映射范围内的返回 null） */
    private String windowsOf(Path container) {
        if (portable) {
            String s = container.toAbsolutePath().normalize().toString();
            if (s.length() >= 2 && s.charAt(1) == ':') {
                return Character.toUpperCase(s.charAt(0)) + s.substring(1);
            }
            return s;
        }
        String c = container.normalize().toString().replace('\\', '/');
        for (Map.Entry<String, String> e : DRIVE_MOUNTS.entrySet()) {
            String mount = e.getValue();
            if (c.equals(mount)) {
                return e.getKey().toUpperCase() + ":\\";
            }
            if (c.startsWith(mount + "/")) {
                String rest = c.substring(mount.length() + 1).replace('/', '\\');
                return e.getKey().toUpperCase() + ":\\" + rest;
            }
        }
        return null;
    }

    /** 配置根目录对应的可访问路径集合（全部不可映射时报错） */
    private List<Path> mappedRootsOrThrow(long userId) {
        List<Path> out = new ArrayList<>();
        for (String r : roots(userId)) {
            Path c = toContainer(r);
            if (c != null) {
                out.add(c);
            }
        }
        if (out.isEmpty()) {
            throw new BizException(portable
                    ? "媒体库目录无效或不可访问，请在 设置 中调整本地媒体库目录"
                    : "媒体库目录未挂载到容器（当前仅挂载 D 盘），请在 设置 → 下载设置 调整目录");
        }
        return out;
    }

    /** 路径必须落在某个配置根目录范围内，返回可访问路径 */
    private Path mustUnderRoot(long userId, String windowsPath) {
        Path c = toContainer(windowsPath);
        if (c == null) {
            throw new BizException(portable
                    ? "「" + windowsPath + "」路径格式无效"
                    : "「" + windowsPath + "」不在已挂载盘内（当前仅挂载 D 盘）");
        }
        for (Path r : mappedRootsOrThrow(userId)) {
            if (c.equals(r) || c.startsWith(r)) {
                return c;
            }
        }
        throw new BizException("「" + windowsPath + "」不在本地媒体库目录内，请在 设置 中调整本地媒体库目录");
    }

    private Path mustAllowedDir(long userId, String windowsPath) {
        Path c = mustUnderRoot(userId, windowsPath);
        if (!Files.isDirectory(c)) {
            throw new BizException("目录不存在或不可访问：" + windowsPath + "（若刚移动过磁盘目录，请确认路径正确）");
        }
        return c;
    }

    private Path mustAllowedFile(long userId, String windowsPath) {
        Path c = mustUnderRoot(userId, windowsPath);
        if (!Files.isRegularFile(c)) {
            throw new BizException("「" + windowsPath + "」不存在或不是文件（可能已被移动/删除）");
        }
        if (!UploadService.ALLOWED_EXT.contains(extOf(c.getFileName().toString()))) {
            throw new BizException("「" + windowsPath + "」不是支持的音视频格式（mp4/mkv/mov/flv/webm/mp3/m4a/wav）");
        }
        return c;
    }

    private static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
    }
}
