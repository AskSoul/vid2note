package com.vid2note.learn;

import com.vid2note.auth.LoginUser;
import com.vid2note.common.api.Result;
import com.vid2note.learn.dto.DictLibraryVO;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** 词典库：内置 ECDICT 下载导入 / 自定义词典上传 / 启用与默认设置 / 删除 */
@RestController
@RequestMapping("/api/learn/dicts")
public class LearnDictController {

    private final DictLibraryService libraryService;
    private final LlmDictService llmDictService;

    public LearnDictController(DictLibraryService libraryService, LlmDictService llmDictService) {
        this.libraryService = libraryService;
        this.llmDictService = llmDictService;
    }

    public record DictActionReq(boolean enabled) {
    }

    private static DictLibraryVO toVO(LearnDict d, boolean isDefault) {
        return new DictLibraryVO(d.getId(), d.getName(), d.getKind(),
                d.getWordCount() == null ? 0 : d.getWordCount(),
                d.getEnabled() != null && d.getEnabled() == 1,
                isDefault,
                d.getStatus() == null ? LearnDict.STATUS_READY : d.getStatus(),
                d.getErrorMsg());
    }

    @GetMapping
    public Result<List<DictLibraryVO>> list(@AuthenticationPrincipal LoginUser user) {
        List<LearnDict> rows = libraryService.list(user.id());
        // 默认词典 = 排序最前（sort_order 最小）的一项
        long defaultId = rows.isEmpty() ? -1 : rows.get(0).getId();
        return Result.ok(rows.stream().map(d -> toVO(d, d.getId() == defaultId)).toList());
    }

    /** 下载内置词典（ECDICT，MIT 可商用）并导入：异步执行，轮询本接口看 status */
    @PostMapping("/builtin")
    public Result<DictLibraryVO> downloadBuiltin(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(toVO(libraryService.startBuiltinDownload(user.id()), false));
    }

    /** 生成 LLM 英汉词典（当前大模型为缺音标单词补齐英美音标）：异步执行，轮询本接口看进度 */
    @PostMapping("/llm")
    public Result<DictLibraryVO> generateLlm(@AuthenticationPrincipal LoginUser user) {
        return Result.ok(toVO(llmDictService.start(user.id()), false));
    }

    /** 上传自定义词典 CSV（ECDICT 兼容表头，或 word,phonetic,translation 最简三列） */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<DictLibraryVO> upload(@AuthenticationPrincipal LoginUser user,
                                 @RequestParam("file") MultipartFile file,
                                 @RequestParam(value = "name", required = false) String name) throws Exception {
        if (file == null || file.isEmpty()) {
            return Result.fail(40001, "请选择词典 CSV 文件");
        }
        if (file.getSize() > 500L * 1024 * 1024) {
            return Result.fail(40001, "词典文件过大（上限 500MB）");
        }
        String fileName = file.getOriginalFilename();
        String baseName = name;
        if (baseName == null || baseName.isBlank()) {
            baseName = fileName == null ? "自定义词典" : fileName.replaceAll("\\.[cC][sS][vV]$", "").trim();
        }
        LearnDict row = libraryService.importCustom(user.id(), baseName, file.getInputStream());
        return Result.ok(toVO(row, false));
    }

    @PutMapping("/{id}/enabled")
    public Result<Void> setEnabled(@AuthenticationPrincipal LoginUser user, @PathVariable long id,
                                   @RequestBody DictActionReq req) {
        libraryService.setEnabled(user.id(), id, req.enabled());
        return Result.ok();
    }

    @PutMapping("/{id}/default")
    public Result<Void> setDefault(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        libraryService.setDefault(user.id(), id);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@AuthenticationPrincipal LoginUser user, @PathVariable long id) {
        libraryService.delete(user.id(), id);
        return Result.ok();
    }
}
